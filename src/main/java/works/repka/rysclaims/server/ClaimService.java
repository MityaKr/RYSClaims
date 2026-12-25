package works.repka.rysclaims.server;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;
import works.repka.rysclaims.data.Chunks;
import works.repka.rysclaims.data.Claim;
import works.repka.rysclaims.data.ClaimData;
import works.repka.rysclaims.data.Limits;
import works.repka.rysclaims.data.PlayerBonus;
import works.repka.rysclaims.data.Plot;
import works.repka.rysclaims.data.Plots;
import works.repka.rysclaims.data.Rights;
import works.repka.rysclaims.data.Settings;
import works.repka.rysclaims.data.TeamLand;

/**
 * Вся логика земли без игры: занять, освободить с отсчётом, оставить, прогрузить, права. Клиенту не верим: каждое действие
 * проверяет право управления ({@link #PERM_CLAIM}, {@link #PERM_FORCE}, {@link #PERM_RIGHTS} через таблицу прав RYSTeams),
 * измерение и лимит. Оператор ({@code admin}) идёт мимо прав и лимитов, но не мимо чужой земли.
 *
 * <p>Измерение здесь строка id ({@code minecraft:overworld}), чанк упакован {@link Chunks#pack}. Время это миллисекунды от
 * эпохи из {@code clock}: отсчёт освобождения переживает перезапуск сервера.
 */
public final class ClaimService {
    public static final String PERM_CLAIM = "rysclaims:claim";
    public static final String PERM_FORCE = "rysclaims:force";
    public static final String PERM_RIGHTS = "rysclaims:rights";
    /** Расстояние в чанках, в котором машина на своей земле считается «рядом» с целью. */
    public static final int MACHINE_REACH = 2;

    /** Почему чанк пропущен. */
    public enum Skip {
        /** Нет права управления землёй в своей команде. */
        NO_RIGHT,
        /** Измерение без привата. */
        DIMENSION,
        /** Чанк уже чей-то другой. */
        OTHER_TEAM,
        /** Чанк уже свой / прогрузка уже в нужном положении / уже освобождается. */
        ALREADY,
        /** Не хватает лимита чанков. */
        LIMIT,
        /** Не хватает лимита прогрузки. */
        FORCE_LIMIT,
        /** Не рядом со своей землёй (настройка «Новый чанк только рядом со своим»). */
        NOT_ADJACENT,
        /** Чанк ничей. */
        NOT_CLAIMED,
        /** Чанк чужой: освобождать и прогружать нельзя. */
        NOT_OWNER,
        /** Чанк освобождается: прогрузку на нём не включить. */
        RELEASING,
        /** Сервер закрыл командам правку прав или закрепил переключатель. */
        LOCKED,
        /** Игрок или участок не найден. */
        NOT_FOUND,
        /** Ближе буфера к земле чужой команды (настройка {@code bufferChunks}). */
        BUFFER,
        /** Чанк в аренде у этой команды: освобождать нельзя, по сроку он вернётся хозяину. */
        LEASED
    }

    /** Итог действия: сколько сделано, сколько пропущено и почему. */
    public static final class Result {
        public int done;
        public final EnumMap<Skip, Integer> skipped = new EnumMap<>(Skip.class);
        public final LongList changed = new LongArrayList();

        void skip(Skip why) {
            skipped.merge(why, 1, Integer::sum);
        }

        void skip(Skip why, int n) {
            if (n > 0) skipped.merge(why, n, Integer::sum);
        }

        public int skippedTotal() {
            int n = 0;
            for (int v : skipped.values()) n += v;
            return n;
        }

        @Override
        public String toString() {
            return "done=" + done + " skipped=" + skipped;
        }
    }

    /** Что сервис сообщает наружу: слушателям контракта и прогрузке. Зовётся после правки данных. */
    public interface Hooks {
        default void claimed(UUID team, String dimension, LongList chunks) {}

        default void released(UUID team, String dimension, LongList chunks) {}

        /** У команды изменилось что-то, что влияет на прогрузку. */
        default void forceChanged(UUID team) {}

        /** Данные изменились: пора отметить файл для записи. */
        default void dirty() {}

        /** Что можно игрокам на чьей-то земле могло смениться: версия прав растёт, клиентам рассылка ({@code ClaimSync}). */
        default void accessChanged() {}

        /** Кто видит землю команды на карте сменилось: подписчикам регионы заново. */
        default void visibilityChanged(UUID team) {}

        /** Участки команды пересчитаны или переименованы; {@code events}: слияния и разрезы для ленты. */
        default void plotsChanged(UUID team, List<Plots.Event> events) {}

        /** Переключатели, доверенные или видимость земли команды сменились: окну участников новое состояние. */
        default void landChanged(UUID team) {}

        /** Игрок занял, освободил, включил или выключил прогрузку на {@code count} чанках своей команды (лента). */
        default void landEdited(UUID actor, UUID team, String op, int count) {}

        /** Неделя сверх лимита после слияния кончилась: лишние чанки пошли на освобождение. */
        default void overLimitReleased(UUID team, int count) {}

        /** Полученная земля не влезла в лимит прогрузки команды: на {@code count} её чанках прогрузка снята. */
        default void forceTrimmed(UUID team, int count) {}

        /** Участок перешёл к другой команде: насовсем ({@code days} 0), в аренду на {@code days} дней или вернулся из аренды (-1). */
        default void plotMoved(UUID from, UUID to, String name, int count, int days) {}

        /** Простой команды: {@code kind} warn (неделя до снятия земли), unforce (прогрузка снята), unclaim (земля освобождается). */
        default void idle(UUID team, String kind, int count, int days) {}
    }

    private final ClaimData data;
    private final Supplier<Settings> settings;
    private final Teams teams;
    private final LongSupplier clock;
    private final Hooks hooks;
    /** Освобождаемые чанки по измерениям: тик смотрит только их. */
    private final Map<String, LongSet> pending = new HashMap<>();
    /** Режим оператора: защита для этих игроков снята. Живёт до перезапуска. */
    private final Set<UUID> bypass = new HashSet<>();
    /** Последнее слияние на случай отмены: что ушло от команды. */
    private final Map<UUID, Merge> merges = new HashMap<>();

    /**
     * {@code leases}: аренды, в которых слияние заменило команду; {@code forced}: сколько прогрузки было у уходящей;
     * {@code unforced}: где её сняло слияние.
     */
    private record Merge(UUID into, Map<String, LongList> chunks, int bonusClaims, int bonusForce, ClaimData.PlotSnapshot fromPlots,
                         ClaimData.PlotSnapshot intoPlots, List<MovedLease> leases, int forced, Map<String, LongList> unforced) {}

    /** Запись аренды: какой была до слияния и она же в данных сейчас. */
    private record MovedLease(net.minecraft.nbt.CompoundTag before, net.minecraft.nbt.CompoundTag live) {}

    /**
     * Бывшие участники распавшихся команд с ролями (автор 24.12): пока земля освобождается, она для них своя, но управлять ею
     * они не могут. Хранится в записи архива распада ({@code members}), здесь готовый ответ для {@link #relation}.
     */
    private final Map<UUID, Map<UUID, String>> former = new HashMap<>();
    /** Состав команды, которая распадается прямо сейчас: собирает {@link #left}, забирает {@link #disbanded}. */
    private final Map<UUID, Map<UUID, String>> leaving = new HashMap<>();

    public ClaimService(ClaimData data, Supplier<Settings> settings, Teams teams, LongSupplier clock, Hooks hooks) {
        this.data = data;
        this.settings = settings;
        this.teams = teams;
        this.clock = clock;
        this.hooks = hooks;
        for (String dim : data.dimensions()) {
            for (Long2ObjectMap.Entry<Claim> e : data.claims(dim).long2ObjectEntrySet()) {
                if (e.getValue().releasing()) pending.computeIfAbsent(dim, d -> new LongOpenHashSet()).add(e.getLongKey());
            }
        }
        rebuildPlots();
    }

    // ---- участки ----

    /**
     * Пересчёт всех участков без событий в ленту: файл 0.1 (номеров нет), переезд с FTB. Чанк без номера получает номер
     * соседей или новый участок без имени.
     */
    public void rebuildPlots() {
        readFormer();
        Map<UUID, Set<String>> byTeam = new LinkedHashMap<>();
        for (String dim : data.dimensions()) {
            for (Claim c : data.claims(dim).values()) byTeam.computeIfAbsent(c.team(), t -> new HashSet<>()).add(dim);
        }
        for (Map.Entry<UUID, TeamLand> e : data.lands().entrySet()) {
            for (Plot p : e.getValue().plots.values()) byTeam.computeIfAbsent(e.getKey(), t -> new HashSet<>()).add(p.dim);
        }
        byTeam.forEach((team, dims) -> {
            for (String dim : dims) Plots.rebuild(data, team, dim);
        });
        hooks.dirty();
    }

    /** Пересчёт участков команды в измерении после перемены её земли; события уходят наружу. */
    private void plots(UUID team, String dim) {
        List<Plots.Event> events = Plots.rebuild(data, team, dim);
        hooks.plotsChanged(team, events);
    }

    public @Nullable Plot plot(UUID team, int id) {
        TeamLand land = data.land(team);
        return land == null ? null : land.plots.get(id);
    }

    /** Чанки участка. */
    public LongList plotChunks(UUID team, int id) {
        LongList out = new LongArrayList();
        Plot p = plot(team, id);
        if (p == null) return out;
        for (Long2ObjectMap.Entry<Claim> e : data.claims(p.dim).long2ObjectEntrySet()) {
            Claim c = e.getValue();
            if (c.plot() == id && c.team().equals(team)) out.add(e.getLongKey());
        }
        return out;
    }

    /** Участок чанка или null. */
    public @Nullable Plot plotAt(String dim, long chunk) {
        Claim c = data.get(dim, chunk);
        return c == null ? null : plot(c.team(), c.plot());
    }

    /** Переименовать участок (право «занимать и освобождать»). Пустое имя возвращает «Участок N». */
    public boolean renamePlot(@Nullable UUID actor, UUID team, int id, String name, boolean admin) {
        if (!admin && (actor == null || !manages(actor, team, PERM_CLAIM))) return false;
        Plot p = plot(team, id);
        if (p == null) return false;
        String n = cleanName(name);
        if (n.equals(p.name)) return true;
        p.name = n;
        hooks.plotsChanged(team, List.of());
        hooks.dirty();
        return true;
    }

    /** Имя участка: без управляющих знаков и кодов цвета, не длиннее {@link Plots#MAX_NAME}. */
    public static String cleanName(String name) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < name.length() && b.length() < Plots.MAX_NAME; i++) {
            char ch = name.charAt(i);
            if (ch == '§') {
                i++; // код цвета за знаком тоже
                continue;
            }
            if (ch < 32 || ch == 127) continue;
            b.append(ch);
        }
        return b.toString().trim();
    }

    public ClaimData data() {
        return data;
    }

    public Settings settings() {
        return settings.get();
    }

    public Teams teams() {
        return teams;
    }

    // ---- лимиты ----

    public Limits limits(UUID team) {
        return Limits.of(settings.get(), data.land(team), teams.members(team), teams.leader(team), data::bonus);
    }

    /** Добавка команде от оператора или награды: прибавляется к имеющейся. */
    public void addBonus(UUID team, int claims, int force) {
        TeamLand land = data.landOrCreate(team);
        land.bonusClaims += claims;
        land.bonusForce += force;
        hooks.forceChanged(team);
        hooks.dirty();
    }

    /** Личная добавка игрока: прибавляется к имеющейся. */
    public void addPlayerBonus(UUID player, int claims, int force) {
        var b = data.bonusOrCreate(player);
        b.claims += claims;
        b.force += force;
        hooks.forceChanged(teams.teamOf(player));
        hooks.dirty();
    }

    // ---- занять, освободить, прогрузить ----

    /**
     * Занимает чанки по порядку списка, пока хватает лимита: при нехватке занимается начало списка (квадрат идёт от
     * центра). {@code actor} null значит консоль или оператор от имени команды.
     */
    public Result claim(@Nullable UUID actor, UUID team, String dim, LongList chunks, boolean admin) {
        Result r = new Result();
        if (!admin && (actor == null || !manages(actor, team, PERM_CLAIM))) {
            r.skip(Skip.NO_RIGHT, chunks.size());
            return r;
        }
        Settings s = settings.get();
        if (!s.claimable(dim)) {
            r.skip(Skip.DIMENSION, chunks.size());
            return r;
        }
        int limit = limits(team).claims;
        int have = data.claimed(team);
        boolean adjacent = s.adjacentOnly && !admin;
        boolean any = adjacent && hasLand(team, dim);
        long now = clock.getAsLong();
        LongList todo = new LongArrayList(chunks);
        it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap buffered = null;
        boolean progress = true;
        while (!todo.isEmpty() && progress) {
            progress = false;
            LongList later = new LongArrayList();
            for (int i = 0; i < todo.size(); i++) {
                long chunk = todo.getLong(i);
                if (Chunks.sablePlot(chunk)) {
                    r.skip(Skip.DIMENSION);
                    continue;
                }
                Claim c = data.get(dim, chunk);
                if (c != null) {
                    if (!c.team().equals(team)) r.skip(Skip.OTHER_TEAM);
                    else if (c.releasing()) {
                        keepOne(dim, chunk, c);
                        r.done++;
                    } else r.skip(Skip.ALREADY);
                    continue;
                }
                if (!admin && have >= limit) {
                    r.skip(Skip.LIMIT);
                    continue;
                }
                if (adjacent && any && !touches(team, dim, chunk)) {
                    later.add(chunk);
                    continue;
                }
                // буфер дороже соседства (квадрат вокруг чанка): после него и один раз на чанк (разбор логики 19.11, пункт 3)
                if (!admin && s.bufferChunks > 0) {
                    if (buffered == null) buffered = new it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap();
                    final UUID tm = team;
                    final String dm = dim;
                    if (buffered.computeIfAbsent(chunk, ch -> nearStranger(tm, dm, ch, s.bufferChunks))) {
                        r.skip(Skip.BUFFER);
                        continue;
                    }
                }
                data.put(dim, chunk, team, actor, now);
                any = true;
                have++;
                r.done++;
                r.changed.add(chunk);
                progress = true;
            }
            todo = later;
        }
        r.skip(Skip.NOT_ADJACENT, todo.size());
        if (r.done > 0) {
            data.edited();
            hooks.dirty();
        }
        if (!r.changed.isEmpty()) {
            plots(team, dim);
            hooks.claimed(team, dim, r.changed);
            if (actor != null) hooks.landEdited(actor, team, "claim", r.changed.size());
        }
        return r;
    }

    /**
     * Есть ли в {@code radius} чанках (квадрат) земля другой команды, кроме союзников (план, раздел 6 «Потом»: буфер «чужим
     * нельзя занимать ближе N чанков»). Своя земля и земля союза буфера не держат.
     */
    boolean nearStranger(UUID team, String dim, long chunk, int radius) {
        int cx = Chunks.x(chunk), cz = Chunks.z(chunk);
        java.util.Set<UUID> allies = null;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                UUID o = data.owner(dim, Chunks.pack(cx + dx, cz + dz));
                if (o == null || o.equals(team)) continue;
                if (allies == null) allies = new java.util.HashSet<>(teams.allies(team));
                if (!allies.contains(o)) return true;
            }
        }
        return false;
    }

    /** Освобождает с отсчётом: до его конца чанки защищены, прогружены и входят в лимит. */
    public Result release(@Nullable UUID actor, UUID team, String dim, LongList chunks, boolean admin) {
        Result r = new Result();
        if (!admin && (actor == null || !manages(actor, team, PERM_CLAIM))) {
            r.skip(Skip.NO_RIGHT, chunks.size());
            return r;
        }
        int seconds = settings.get().releaseSeconds;
        long at = clock.getAsLong() + seconds * 1000L;
        LongList now = new LongArrayList();
        for (int i = 0; i < chunks.size(); i++) {
            long chunk = chunks.getLong(i);
            Claim c = data.get(dim, chunk);
            if (c == null) r.skip(Skip.NOT_CLAIMED);
            else if (!c.team().equals(team)) r.skip(Skip.NOT_OWNER);
            else if (c.releasing()) r.skip(Skip.ALREADY);
            // арендатор чужой участок не освобождает: он вернётся хозяину по сроку
            else if (!admin && leaseOf(team, dim, chunk) != null) r.skip(Skip.LEASED);
            else {
                r.done++;
                r.changed.add(chunk);
                if (seconds <= 0) now.add(chunk);
                else {
                    data.setRelease(c, at);
                    pending.computeIfAbsent(dim, d -> new LongOpenHashSet()).add(chunk);
                }
            }
        }
        if (!now.isEmpty()) drop(dim, now);
        if (r.done > 0) {
            data.edited();
            hooks.dirty();
            if (actor != null) hooks.landEdited(actor, team, "release", r.done);
        }
        return r;
    }

    /**
     * Освобождает свои чанки команды сразу, без отсчёта: постройка мода ушла (ядро 1.24, {@code ClaimsApi.release}).
     * Арендованные чужие чанки не освобождаются, они вернутся хозяину по сроку.
     */
    public Result releaseNow(UUID team, String dim, LongList chunks) {
        Result r = new Result();
        LongList gone = new LongArrayList();
        LongSet waiting = pending.get(dim);
        for (int i = 0; i < chunks.size(); i++) {
            long chunk = chunks.getLong(i);
            Claim c = data.get(dim, chunk);
            if (c == null) r.skip(Skip.NOT_CLAIMED);
            else if (!c.team().equals(team)) r.skip(Skip.NOT_OWNER);
            else if (leaseOf(team, dim, chunk) != null) r.skip(Skip.LEASED);
            else {
                if (waiting != null) waiting.remove(chunk);
                gone.add(chunk);
                r.done++;
                r.changed.add(chunk);
            }
        }
        if (waiting != null && waiting.isEmpty()) pending.remove(dim);
        if (!gone.isEmpty()) {
            drop(dim, gone);
            data.edited();
        }
        return r;
    }

    /** Отменяет все идущие освобождения команды. Возвращает число оставленных чанков. */
    public int keep(@Nullable UUID actor, UUID team, boolean admin) {
        if (!admin && (actor == null || !manages(actor, team, PERM_CLAIM))) return -1;
        int n = 0;
        for (Map.Entry<String, LongSet> e : pending.entrySet()) {
            LongList mine = new LongArrayList();
            for (long chunk : e.getValue()) {
                Claim c = data.get(e.getKey(), chunk);
                if (c != null && c.team().equals(team)) mine.add(chunk);
            }
            for (long chunk : mine) {
                keepOne(e.getKey(), chunk, data.get(e.getKey(), chunk));
                n++;
            }
        }
        pending.values().removeIf(LongSet::isEmpty);
        if (n > 0) hooks.dirty();
        return n;
    }

    private void keepOne(String dim, long chunk, Claim c) {
        data.setRelease(c, 0);
        LongSet set = pending.get(dim);
        if (set != null) set.remove(chunk);
    }

    /** Включает или выключает прогрузку. */
    public Result load(@Nullable UUID actor, UUID team, String dim, LongList chunks, boolean on, boolean admin) {
        Result r = new Result();
        if (!admin && (actor == null || !manages(actor, team, PERM_FORCE))) {
            r.skip(Skip.NO_RIGHT, chunks.size());
            return r;
        }
        int limit = limits(team).force;
        for (int i = 0; i < chunks.size(); i++) {
            long chunk = chunks.getLong(i);
            Claim c = data.get(dim, chunk);
            if (c == null) r.skip(Skip.NOT_CLAIMED);
            else if (!c.team().equals(team)) r.skip(Skip.NOT_OWNER);
            else if (c.force() == on) r.skip(Skip.ALREADY);
            else if (on && c.releasing()) r.skip(Skip.RELEASING);
            else if (on && !admin && data.forced(team) >= limit) r.skip(Skip.FORCE_LIMIT);
            else {
                data.setForce(c, on);
                r.done++;
                r.changed.add(chunk);
            }
        }
        if (r.done > 0) {
            data.edited();
            hooks.forceChanged(team);
            hooks.dirty();
            if (actor != null) hooks.landEdited(actor, team, on ? "load" : "unload", r.done);
        }
        return r;
    }

    /** Завершает освобождения, у которых вышел срок. Зовётся раз в секунду. */
    public void tick() {
        if (pending.isEmpty()) return;
        long now = clock.getAsLong();
        for (Map.Entry<String, LongSet> e : new LinkedHashMap<>(pending).entrySet()) {
            LongList due = new LongArrayList();
            for (long chunk : e.getValue()) {
                Claim c = data.get(e.getKey(), chunk);
                if (c == null || !c.releasing() || c.releaseAt() <= now) due.add(chunk);
            }
            if (due.isEmpty()) continue;
            e.getValue().removeAll(due);
            drop(e.getKey(), due);
        }
        pending.values().removeIf(LongSet::isEmpty);
    }

    /** Сколько чанков команды сейчас освобождается и когда освободится первый. */
    public long[] releasing(UUID team) {
        long count = 0, first = Long.MAX_VALUE;
        for (Map.Entry<String, LongSet> e : pending.entrySet()) {
            for (long chunk : e.getValue()) {
                Claim c = data.get(e.getKey(), chunk);
                if (c == null || !c.team().equals(team)) continue;
                count++;
                first = Math.min(first, c.releaseAt());
            }
        }
        return new long[] {count, count == 0 ? 0 : first};
    }

    private void drop(String dim, LongList chunks) {
        Map<UUID, LongList> byTeam = new LinkedHashMap<>();
        Set<UUID> unforced = new HashSet<>();
        for (int i = 0; i < chunks.size(); i++) {
            long chunk = chunks.getLong(i);
            Claim c = data.remove(dim, chunk);
            if (c == null) continue;
            if (c.force()) unforced.add(c.team());
            byTeam.computeIfAbsent(c.team(), t -> new LongArrayList()).add(chunk);
        }
        for (UUID team : unforced) hooks.forceChanged(team);
        byTeam.forEach((team, list) -> {
            plots(team, dim);
            hooks.released(team, dim, list);
        });
        if (!byTeam.isEmpty()) hooks.dirty();
    }

    private boolean hasLand(UUID team, String dim) {
        for (Claim c : data.claims(dim).values()) if (c.team().equals(team)) return true;
        return false;
    }

    private boolean touches(UUID team, String dim, long chunk) {
        for (long side : Chunks.sides(chunk)) if (team.equals(data.owner(dim, side))) return true;
        return false;
    }

    // ---- права ----

    /** Может ли игрок управлять землёй команды: он в ней и у его роли есть право. */
    public boolean manages(UUID actor, UUID team, String permission) {
        return teams.teamOf(actor).equals(team) && teams.can(actor, permission);
    }

    /** Права и переключатели можно править: сервер это позволяет и у игрока есть право. */
    public boolean editsRights(@Nullable UUID actor, UUID team, boolean admin) {
        if (admin) return true;
        return actor != null && settings.get().teamsEditRights && manages(actor, team, PERM_RIGHTS);
    }

    public boolean bypass(UUID player) {
        return bypass.contains(player);
    }

    /** Кто сейчас в режиме оператора. */
    public java.util.List<UUID> bypassers() {
        return new java.util.ArrayList<>(bypass);
    }

    /** Снимает режим оператора (op сняли, игрок вышел). */
    public void clearBypass(UUID player) {
        if (bypass.remove(player)) hooks.accessChanged();
    }

    /** Переключает режим оператора; возвращает новое состояние. */
    public boolean toggleBypass(UUID player) {
        boolean on = !bypass.remove(player);
        if (on) bypass.add(player);
        hooks.accessChanged();
        return on;
    }

    // ---- правка прав, переключателей, доверенных (окно и команды, проверка права у вызывающего) ----

    private void accessEdited(UUID team) {
        hooks.accessChanged();
        hooks.landChanged(team);
        hooks.dirty();
    }

    /**
     * Правка прав команды: версия прав и рассылка только если таблица на самом деле изменилась (перепроверка 18.11, пункт
     * 7: повтор того же набора не будит всех игроков).
     */
    private void editRights(UUID team, java.util.function.Consumer<Rights> edit) {
        Rights r = data.landOrCreate(team).rights;
        int before = r.bits();
        edit.accept(r);
        if (r.bits() != before) accessEdited(team);
    }

    public void applyPreset(UUID team, Rights.Preset preset) {
        editRights(team, r -> r.apply(preset));
    }

    /** Клетка окна «Права» по столбцу 0.1 (команда, союзники, все), с монотонностью. */
    public void toggleRight(UUID team, Rights.Action a, Rights.Column c, boolean on) {
        editRights(team, r -> r.toggle(a, c, on));
    }

    /** Клетка окна по столбцу роли ({@code Rights.COLUMNS}), с монотонностью. */
    public void toggleRole(UUID team, Rights.Action a, String column, boolean on) {
        editRights(team, r -> r.toggleRole(a, column, on));
    }

    /** Отметка по столбцу таблицы ({@code Rights.COLUMNS} или {@code team}), без монотонности. */
    public void setRight(UUID team, Rights.Action a, String column, boolean on) {
        editRights(team, r -> r.set(a, column, on));
    }

    public void setRights(UUID team, Rights rights) {
        editRights(team, r -> r.copyFrom(rights));
    }

    /** Меняет переключатель; закреплённый сервером не меняется (false). */
    public boolean setFlag(UUID team, TeamLand.Flag f, boolean on) {
        if (settings.get().lockedFlags.containsKey(f)) return false;
        data.landOrCreate(team).flag(f, on);
        accessEdited(team);
        return true;
    }

    /** Действующий переключатель земли команды: закреплённый сервером, иначе свой, иначе по умолчанию. */
    public boolean flag(@Nullable UUID owner, TeamLand.Flag f) {
        Boolean locked = settings.get().lockedFlags.get(f);
        if (locked != null) return locked;
        TeamLand land = owner == null ? null : data.land(owner);
        return land == null ? f.def : land.flag(f);
    }

    public void setVisibility(UUID team, TeamLand.Visibility v) {
        TeamLand land = data.landOrCreate(team);
        if (land.visibility == v) return;
        land.visibility = v;
        hooks.visibilityChanged(team);
        hooks.landChanged(team);
        hooks.dirty();
    }

    /** Настройки журнала команды: лента и тост. */
    public void setLog(UUID team, boolean feed, boolean toast) {
        TeamLand land = data.landOrCreate(team);
        land.logFeed = feed;
        land.logToast = toast;
        hooks.landChanged(team);
        hooks.dirty();
    }

    /** Доверенный игрок: права столбца «Союзники». Возвращает, изменился ли список. */
    public boolean trust(UUID team, UUID player, boolean on) {
        TeamLand land = data.landOrCreate(team);
        boolean changed = on ? land.trusted.add(player) : land.trusted.remove(player);
        if (changed) accessEdited(team);
        return changed;
    }

    /** Кем игрок приходится хозяину земли. */
    public Rights.Relation relation(UUID player, UUID owner) {
        if (player.equals(owner) || teams.teamOf(player).equals(owner)) return Rights.Relation.TEAM;
        TeamLand land = data.land(owner);
        if (land != null && land.legacyMembers.contains(player)) return Rights.Relation.TEAM;
        if (formerRole(player, owner) != null) return Rights.Relation.TEAM;
        Settings s = settings.get();
        if (s.allyMode == Settings.AllyMode.ALL) return Rights.Relation.ALLY;
        if (s.allyMode == Settings.AllyMode.NONE) return Rights.Relation.OTHER;
        if (land != null && land.trusted.contains(player)) return Rights.Relation.ALLY;
        if (teams.allies(owner).contains(teams.teamOf(player))) return Rights.Relation.ALLY;
        return Rights.Relation.OTHER;
    }

    /** Может ли игрок сделать действие в чанке. Одна проверка для событий защиты и для контракта ядра. */
    public boolean can(UUID player, String dim, long chunk, Rights.Action action) {
        Settings s = settings.get();
        if (!s.protection || bypass.contains(player)) return true;
        Claim c = data.get(dim, chunk);
        if (c == null) return !s.wildernessClosed(dim);
        return allows(player, c.team(), action, plotRights(c));
    }

    /** Свои права участка чанка или null (права команды). */
    public @Nullable Rights plotRights(Claim c) {
        if (c.plot() <= 0) return null;
        TeamLand land = data.land(c.team());
        Plot p = land == null ? null : land.plots.get(c.plot());
        return p == null ? null : p.rights;
    }

    /**
     * Свои права участка (план, раздел 6 «Потом»): {@code rights} null возвращает права команды. Правит тот, кому можно
     * права ({@link #editsRights}). Версия прав растёт: клиенты узнают, что у команды права участков разные.
     */
    public boolean setPlotRights(@Nullable UUID actor, UUID team, int plotId, @Nullable Rights rights, boolean admin) {
        if (!editsRights(actor, team, admin)) return false;
        Plot p = plot(team, plotId);
        if (p == null) return false;
        p.rights = rights == null ? null : rights.copy();
        accessEdited(team);
        return true;
    }

    /** Может ли игрок сделать действие на земле команды {@code owner}: то же, что {@link #can}, без поиска чанка (окно, подсказка). */
    public boolean allows(UUID player, UUID owner, Rights.Action action) {
        return allows(player, owner, action, null);
    }

    /**
     * Биты всех четырёх действий на земле команды (порядок {@code Rights.Action}) с одним расчётом отношения и роли (разбор
     * логики 19.11, раздел 5, пункт 8: {@code allows} на каждое действие считал отношение заново).
     */
    public int accessBits(UUID player, UUID owner) {
        Settings s = settings.get();
        int all = (1 << Rights.Action.values().length) - 1;
        if (!s.protection || bypass.contains(player)) return all;
        Rights.Relation rel = relation(player, owner);
        TeamLand land = data.land(owner);
        Rights rights = land == null ? s.defaultRights : land.rights;
        String role = role(player, owner, rel, land);
        int bits = 0;
        for (Rights.Action a : Rights.Action.values()) if (rights.allows(a, rel, role)) bits |= 1 << a.ordinal();
        return bits;
    }

    /**
     * Что земля команды открывает союзу, биты {@code Rights.Action} по порядку: права команды и свои права участков вместе,
     * открытое хоть где-то открыто. Настройка сервера «союзники» учтена: при {@code NONE} союз ничем не лучше чужих.
     */
    public int allyBits(UUID owner) {
        Settings s = settings.get();
        if (!s.protection) return (1 << Rights.Action.values().length) - 1;
        Rights.Relation rel = s.allyMode == Settings.AllyMode.NONE ? Rights.Relation.OTHER : Rights.Relation.ALLY;
        TeamLand land = data.land(owner);
        int bits = allyBits(land == null ? s.defaultRights : land.rights, rel);
        if (land != null) for (Plot p : land.plots.values()) if (p.rights != null) bits |= allyBits(p.rights, rel);
        return bits;
    }

    private static int allyBits(Rights rights, Rights.Relation rel) {
        int bits = 0;
        for (Rights.Action a : Rights.Action.values()) if (rights.allows(a, rel, null)) bits |= 1 << a.ordinal();
        return bits;
    }

    private @Nullable String role(UUID player, UUID owner, Rights.Relation rel, @Nullable TeamLand land) {
        if (rel != Rights.Relation.TEAM || player.equals(owner)) return null;
        if (land != null && land.legacyMembers.contains(player)) return player.equals(land.legacyOwner) ? Rights.LEADER : Rights.MEMBER;
        String was = formerRole(player, owner);
        return was != null ? was : teams.roleOf(player);
    }

    /** Роль игрока в распавшейся команде, чья земля ещё освобождается, или null. */
    private @Nullable String formerRole(UUID player, UUID team) {
        Map<UUID, String> were = former.get(team);
        return were == null ? null : were.get(player);
    }

    /** То же, с правами участка вместо прав команды ({@code plot} null: права команды). */
    public boolean allows(UUID player, UUID owner, Rights.Action action, @Nullable Rights plot) {
        Settings s = settings.get();
        if (!s.protection || bypass.contains(player)) return true;
        Rights.Relation rel = relation(player, owner);
        TeamLand land = data.land(owner);
        Rights rights = plot != null ? plot : land == null ? s.defaultRights : land.rights;
        return rights.allows(action, rel, role(player, owner, rel, land));
    }

    /**
     * Может ли машина действовать (план, раздел 11, «Машины»): профиль участника с его правами, затем место (машина на
     * земле той же команды не дальше {@link #MACHINE_REACH} чанков), иначе переключатель «Машины снаружи».
     *
     * @param from чанк машины или {@code Long.MIN_VALUE}, если место неизвестно
     */
    public boolean canMachine(String dim, long from, @Nullable UUID profile, long target, Rights.Action action) {
        return canMachine(dim, from, profile, target, action, MACHINE_REACH);
    }

    /**
     * То же с дальностью «рядом» в чанках. Машинам с дальним действием (лазер Oritech, постройка RFTools, пространственный
     * ввод-вывод AE2) место берётся из блок-сущности, ему можно верить на любом расстоянии: обе точки на земле одной команды.
     */
    public boolean canMachine(String dim, long from, @Nullable UUID profile, long target, Rights.Action action, int reach) {
        Settings s = settings.get();
        if (!s.protection) return true;
        UUID owner = data.owner(dim, target);
        if (owner == null) return true;
        TeamLand land = data.land(owner);
        if (profile != null && flag(owner, TeamLand.Flag.MACHINES_PROFILE) && can(profile, dim, target, action)) {
            return true;
        }
        if (from != Long.MIN_VALUE && owner.equals(data.owner(dim, from))
            && Math.abs(Chunks.x(from) - Chunks.x(target)) <= reach
            && Math.abs(Chunks.z(from) - Chunks.z(target)) <= reach) {
            return flag(owner, TeamLand.Flag.MACHINES_INSIDE);
        }
        return flag(owner, TeamLand.Flag.MACHINES_OUTSIDE);
    }

    /**
     * Фейковый игрок из события (разбор фейков 20.11): одно решение для установки, разрушения и нажатий машин.
     * <ol>
     *   <li>свободная земля: открытая всем, закрытая только хозяину фейка с правом;</li>
     *   <li>имя фейка в списке команды земли ({@code machineNames}): можно;</li>
     *   <li>хозяин фейка ({@link works.repka.rysclaims.data.FakeProfiles#owner}: не общий профиль мода) с правом на этой земле
     *       («Машины с профилем»): можно, свой и доверенный участок открыт, чужой нет;</li>
     *   <li>место машины известно (тикающая блок-сущность): на земле той же команды решает «Машины на земле команды», на
     *       любом расстоянии (месту блок-сущности верим);</li>
     *   <li>иначе, в том числе машина через границу с чужой или свободной земли, решает «Машины снаружи».</li>
     * </ol>
     *
     * @param from  чанк машины или {@code Long.MIN_VALUE}, если место неизвестно
     * @param owner хозяин фейка или null (общий профиль мода)
     * @param name  имя профиля фейка
     */
    public boolean canFake(String dim, long from, @Nullable UUID owner, String name, long target, Rights.Action action) {
        Settings s = settings.get();
        if (!s.protection) return true;
        UUID land = data.owner(dim, target);
        if (land == null) return !s.wildernessClosed(dim) || owner != null && can(owner, dim, target, action);
        TeamLand t = data.land(land);
        if (t != null && t.machineNames.contains(name)) return true;
        return canMachine(dim, from, owner, target, action, Integer.MAX_VALUE);
    }

    /** Почему отказано: строка у прицела и в журнале (план, раздел 11, «Что видит игрок при отказе»). */
    public enum Reason {
        BUILD, OPEN, USE, ENTITY, FLUID, PVP,
        /** Своя команда, но у роли нет права. */
        GUEST,
        /** Свободная земля закрыта сервером. */
        WILDERNESS,
        /** Машина: профиль не участник, место неизвестно или снаружи. */
        MACHINE,
        /** Взрыв не тронул блоки земли (только журнал). */
        EXPLOSION,
        /** Оператор правил землю команды в режиме оператора (только журнал). */
        OPERATOR,
        /** Хозяин могилы сломал её на чужой земле (только журнал). */
        GRAVE,
        /** Разборка постройки положила бы блоки на землю, закрытую ей: постройка остаётся собранной. */
        DISASSEMBLE;

        public String key() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        public static Reason of(Rights.Action a) {
            return switch (a) {
                case BUILD -> BUILD;
                case OPEN -> OPEN;
                case USE -> USE;
                case ENTITY -> ENTITY;
            };
        }

        public static @Nullable Reason parse(String key) {
            for (Reason r : values()) if (r.key().equals(key)) return r;
            return null;
        }
    }

    /** Причина отказа игроку в чанке (зовётся только после отказа {@link #can}). */
    public Reason reason(UUID player, String dim, long chunk, Rights.Action action) {
        UUID owner = data.owner(dim, chunk);
        if (owner == null) return Reason.WILDERNESS;
        if (relation(player, owner) == Rights.Relation.TEAM) return Reason.GUEST;
        return Reason.of(action);
    }

    /**
     * Может ли жидкость, огонь или поршень перейти из чанка {@code from} в чанк {@code to}: в тот же чанк и на ничью землю
     * всегда, на землю другой команды (в том числе со свободной) только если сервер это разрешил ({@code allowed}).
     */
    public boolean mayCross(String dim, long from, long to, boolean allowed) {
        if (from == to || allowed || !settings.get().protection) return true;
        UUID target = data.owner(dim, to);
        return target == null || target.equals(data.owner(dim, from));
    }

    /**
     * Предмет из {@code from} в {@code to} (воронка, выбрасыватель): как {@link #mayCross}, но со свободной земли можно и на
     * землю команды (разбор скептика 18.11, риск 8): цепочка воронок от фермы на свободной земле к своей базе не встаёт
     * молча. Положить предмет в чужой сундук не опаснее, чем бросить его рядом; между землями разных команд закрыто.
     */
    public boolean mayInsert(String dim, long from, long to, boolean allowed) {
        if (from == to || allowed || !settings.get().protection) return true;
        UUID target = data.owner(dim, to);
        if (target == null) return true;
        UUID source = data.owner(dim, from);
        return source == null || target.equals(source);
    }

    /**
     * Взрыв без хозяина ломает блок чанка {@code chunk}, если его центр в чанке {@code center}: ничья земля всегда; иначе по
     * настройке сервера, при «свои» только земля той же команды, что центр, и с переключателем «Свои взрывы ломают блоки».
     */
    public boolean ownerlessExplosion(String dim, long center, long chunk) {
        Settings s = settings.get();
        if (!s.protection) return true;
        UUID owner = data.owner(dim, chunk);
        if (owner == null) return true;
        return switch (s.ownerless) {
            case ALWAYS -> true;
            case NEVER -> false;
            case OWN -> {
                yield owner.equals(data.owner(dim, center)) && flag(owner, TeamLand.Flag.OWN_EXPLOSIONS);
            }
        };
    }

    /**
     * То же для взрыва с известным местом появления (ТНТ, вагонетка с ТНТ): {@code spawn} это чанк, где заряд появился. Оба
     * чанка должны быть своими: иначе заряд из ТНТ-пушки за границей взрывался бы на базе как её собственный.
     */
    public boolean ownerlessExplosion(String dim, long spawn, long center, long chunk) {
        return ownerlessExplosion(dim, center, chunk) && (spawn == center || ownerlessExplosion(dim, spawn, chunk));
    }

    // ---- события команд ----

    /** Сколько живёт отсчёт освобождения земли распавшейся команды и лишней земли после слияния, и запись архива. */
    public static final long WEEK_MS = 7L * 24 * 3600 * 1000;
    /** Сколько после ухода можно забрать свои чанки. */
    public static final long TAKE_MS = 3600_000L;

    /**
     * Отдать личную землю команде (ответ «Отдать» на вопрос {@code 45}, {@code /claims personal give}): переходит вся, если
     * хватает лимита команды, иначе остаётся личной.
     */
    public boolean joined(UUID team, UUID player) {
        if (team.equals(player) || data.claimed(player) == 0) return false;
        if (!personalFits(team, player)) return false;
        var moved = data.transfer(player, team);
        // только эти чанки игрок может забрать при уходе; снятое в аренду остаётся в аренде, теперь у команды
        for (Map.Entry<String, LongList> e : moved.entrySet()) {
            for (long chunk : e.getValue()) data.brought(e.getKey(), chunk, leaseOf(player, e.getKey(), chunk) == null);
        }
        moveLeases(player, team, false);
        trimForce(team, moved);
        PlayerBonus b = data.bonus(player);
        if (b != null) b.keepPersonal = false;
        after(player, team, moved);
        return true;
    }

    /** Нужен ли игроку вопрос о личной земле (макет 45): он в команде, у него есть личная земля, и он не сказал «Оставить». */
    public boolean personalPending(UUID player) {
        if (teams.teamOf(player).equals(player) || data.claimed(player) == 0) return false;
        PlayerBonus b = data.bonus(player);
        return b == null || !b.keepPersonal;
    }

    /** Вопрос о личной земле без ответа повторяется при входе не чаще раза в сутки. */
    public static final long ASK_MS = 24L * 3600 * 1000;

    /** Пора ли спросить: игрок не ответил, и с прошлого раза прошли сутки. */
    public boolean askPersonal(UUID player) {
        if (!personalPending(player)) return false;
        PlayerBonus b = data.bonus(player);
        return b == null || b.askedAt == 0 || clock.getAsLong() - b.askedAt >= ASK_MS;
    }

    /** Вопрос ушёл игроку. */
    public void askedPersonal(UUID player) {
        data.bonusOrCreate(player).askedAt = clock.getAsLong();
        hooks.dirty();
    }

    /** Влезет ли личная земля игрока в лимит команды. */
    public boolean personalFits(UUID team, UUID player) {
        return data.claimed(team) + data.claimed(player) <= limits(team).claims;
    }

    /** «Оставить себе»: земля остаётся личной и закрыта для правок, пока игрок в команде. */
    public void keepPersonal(UUID player) {
        data.bonusOrCreate(player).keepPersonal = true;
        hooks.dirty();
    }

    /**
     * Чанки команды, которые игрок принёс из личной земли (пометка {@code brought}, перепроверка 18.11, пункт 1): их можно
     * забрать при уходе (план, раздел 8). Занятое им для команды (поле {@code by}) остаётся команде.
     */
    public Map<String, LongList> broughtBy(UUID team, UUID player) {
        Map<String, LongList> out = new LinkedHashMap<>();
        for (String dim : data.dimensions()) {
            for (Long2ObjectMap.Entry<Claim> e : data.claims(dim).long2ObjectEntrySet()) {
                Claim c = e.getValue();
                if (c.team().equals(team) && c.brought() && player.equals(c.by()) && !c.releasing()) out.computeIfAbsent(dim, d -> new LongArrayList()).add(e.getLongKey());
            }
        }
        return out;
    }

    /**
     * «Забрать свои чанки»: ушедший игрок забирает у бывшей команды чанки, которые принёс сам, в пределах своего личного
     * лимита. Возвращает, сколько забрано.
     */
    public int takeBack(UUID player, UUID fromTeam) {
        if (fromTeam.equals(player) || teams.teamOf(player).equals(fromTeam)) return 0;
        UUID to = teams.teamOf(player);
        int room = limits(to).claims - data.claimed(to);
        int n = 0;
        Map<String, LongList> moved = new LinkedHashMap<>();
        for (Map.Entry<String, LongList> e : broughtBy(fromTeam, player).entrySet()) {
            for (long chunk : e.getValue()) {
                if (n >= room) break;
                data.reassign(e.getKey(), chunk, to);
                // номер участка бывшей команды новой не годится (перепроверка 18.11, пункт 12)
                data.clearPlot(e.getKey(), chunk);
                // в личную землю чанк вернулся: снова личный, не «принесённый»
                if (to.equals(player)) data.brought(e.getKey(), chunk, false);
                moved.computeIfAbsent(e.getKey(), d -> new LongArrayList()).add(chunk);
                n++;
            }
        }
        if (n > 0) {
            data.edited();
            trimForce(to, moved);
            after(fromTeam, to, moved);
        }
        return n;
    }

    /** Строка предпросмотра слияния (план, раздел 8): сколько земли перейдёт и хватит ли лимита. Второе число: нехватка. */
    public int[] mergePreview(UUID from, UUID into) {
        int n = data.claimed(from);
        int over = data.claimed(into) + n - limits(into).claims;
        return new int[] {n, Math.max(0, over)};
    }

    /**
     * Игрок ушёл из команды. RYSTeams при роспуске зовёт {@code onLeft} на каждого раньше {@code onDisbanded}, лидера первым:
     * если в команде не осталось лидера, она распадается, и состав с ролями запоминается, пока он ещё виден. Кто вышел или
     * исключён раньше, ушёл при лидере и сюда не попадает.
     */
    public void left(UUID team, UUID player) {
        if (team.equals(player)) return;
        UUID leader = teams.leader(team);
        if (leader != null && Rights.LEADER.equals(teams.roleOf(leader))) return;
        Map<UUID, String> were = leaving.computeIfAbsent(team, t -> new LinkedHashMap<>());
        // роль первого ушедшего уже не узнать, но первым уходит лидер
        were.putIfAbsent(player, were.isEmpty() ? Rights.LEADER : Rights.MEMBER);
        for (UUID m : teams.members(team)) if (!m.equals(team)) were.putIfAbsent(m, teams.roleOf(m));
    }

    /** Конец тика: команда, которая не распалась до конца, состава не оставляет. */
    public void forgetLeaving() {
        leaving.clear();
    }

    /** Бывшие участники распавшейся команды, пока её земля освобождается. */
    public Set<UUID> formerMembers(UUID team) {
        return new HashSet<>(former.getOrDefault(team, Map.of()).keySet());
    }

    /**
     * Распавшиеся команды игрока, чья земля ещё освобождается, и сколько дней осталось. {@code login}: только те, о которых
     * ему при входе ещё не говорили; теперь считаются сказанными.
     */
    public Map<UUID, Integer> leavingLand(UUID player, boolean login) {
        Map<UUID, Integer> out = new LinkedHashMap<>();
        long now = clock.getAsLong(), day = 86_400_000L;
        for (net.minecraft.nbt.Tag x : data.archive()) {
            if (!(x instanceof net.minecraft.nbt.CompoundTag t) || !t.hasUUID("team")) continue;
            for (net.minecraft.nbt.Tag y : t.getList("members", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
                if (!(y instanceof net.minecraft.nbt.CompoundTag m) || !m.hasUUID("id") || !m.getUUID("id").equals(player)) continue;
                if (login && m.getBoolean("told")) continue;
                long[] going = releasing(t.getUUID("team"));
                if (going[0] == 0) continue;
                long until = t.getLong("at") + WEEK_MS;
                if (until <= now) until = going[1];
                out.put(t.getUUID("team"), (int) Math.max(1, (until - now + day - 1) / day));
                if (login) {
                    m.putBoolean("told", true);
                    hooks.dirty();
                }
            }
        }
        return out;
    }

    /** Бывшие участники заново из архива: после чтения файла, распада, возврата команды и чистки архива. */
    private void readFormer() {
        former.clear();
        for (net.minecraft.nbt.Tag x : data.archive()) {
            if (!(x instanceof net.minecraft.nbt.CompoundTag t) || !t.hasUUID("team")) continue;
            Map<UUID, String> were = new HashMap<>();
            for (net.minecraft.nbt.Tag y : t.getList("members", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
                if (y instanceof net.minecraft.nbt.CompoundTag m && m.hasUUID("id")) were.put(m.getUUID("id"), m.getString("role"));
            }
            if (!were.isEmpty()) former.put(t.getUUID("team"), were);
        }
    }

    /**
     * Распад (план, раздел 8): вся земля освобождается с отсчётом 7 дней, защита и лимит держатся до конца, запись в архиве
     * на те же 7 дней. Управлять такой землёй может только оператор. Снятые в аренду участки сразу возвращаются хозяевам;
     * сданные остаются у арендаторов до срока. Участники, которых собрал {@link #left}, до конца отсчёта пользуются землёй
     * как раньше.
     */
    public void disbanded(UUID team, String name) {
        Map<UUID, String> were = leaving.remove(team);
        boolean lends = false;
        for (net.minecraft.nbt.CompoundTag l : leases(team)) {
            if (l.getUUID("tenant").equals(team)) finishLease(l);
            else lends = true;
        }
        long at = clock.getAsLong();
        int n = 0;
        for (String dim : data.dimensions()) {
            for (Long2ObjectMap.Entry<Claim> e : data.claims(dim).long2ObjectEntrySet()) {
                Claim c = e.getValue();
                if (!c.team().equals(team) || c.releasing()) continue;
                data.setRelease(c, at + WEEK_MS);
                pending.computeIfAbsent(dim, d -> new LongOpenHashSet()).add(e.getLongKey());
                n++;
            }
        }
        // и без своей земли, если что-то сдано: по записи архива видно, что возвращать уже некому
        if (n == 0 && !lends) return;
        net.minecraft.nbt.CompoundTag entry = new net.minecraft.nbt.CompoundTag();
        entry.putUUID("team", team);
        entry.putString("name", name);
        entry.putLong("at", at);
        entry.putInt("chunks", n);
        net.minecraft.nbt.ListTag members = new net.minecraft.nbt.ListTag();
        if (were != null) {
            were.forEach((id, role) -> {
                net.minecraft.nbt.CompoundTag m = new net.minecraft.nbt.CompoundTag();
                m.putUUID("id", id);
                m.putString("role", role);
                members.add(m);
            });
        }
        entry.put("members", members);
        data.archive(entry);
        readFormer();
        hooks.accessChanged();
        hooks.forceChanged(team);
        hooks.dirty();
    }

    /**
     * Команда вернулась из архива RYSTeams (тот же UUID, событие только {@code onJoined}, перепроверка 18.11, пункт 2):
     * отсчёт распада снимается с чанков, которым его поставил {@link #disbanded} (срок ровно «распад + 7 дней»), запись
     * архива уходит. Чанки, которые до распада освобождал сам игрок, продолжают освобождаться. Возвращает, сколько оставлено.
     */
    public int restored(UUID team) {
        long at = disbandedAt(team);
        if (at < 0) return 0;
        long releaseAt = at + WEEK_MS;
        int n = 0;
        for (String dim : data.dimensions()) {
            for (Long2ObjectMap.Entry<Claim> e : data.claims(dim).long2ObjectEntrySet()) {
                Claim c = e.getValue();
                if (!c.team().equals(team) || c.releaseAt() != releaseAt) continue;
                keepOne(dim, e.getLongKey(), c);
                n++;
            }
        }
        data.archive().removeIf(x -> x instanceof net.minecraft.nbt.CompoundTag t && t.hasUUID("team") && t.getUUID("team").equals(team));
        readFormer();
        hooks.accessChanged();
        hooks.forceChanged(team);
        hooks.dirty();
        return n;
    }

    /** Имя распавшейся команды по записи архива или null. */
    public @Nullable String disbandedName(UUID team) {
        for (int i = data.archive().size() - 1; i >= 0; i--) {
            if (data.archive().get(i) instanceof net.minecraft.nbt.CompoundTag t && t.hasUUID("team") && t.getUUID("team").equals(team)) return t.getString("name");
        }
        return null;
    }

    /** Когда команда распалась, по записи архива; -1: записи нет, команда жива. */
    private long disbandedAt(UUID team) {
        long at = -1;
        for (int i = 0; i < data.archive().size(); i++) {
            if (data.archive().get(i) instanceof net.minecraft.nbt.CompoundTag t && t.hasUUID("team") && t.getUUID("team").equals(team)) {
                at = Math.max(at, t.getLong("at"));
            }
        }
        return at;
    }

    /**
     * Раз в минуту: земля больше лимита после слияния держится 7 дней, потом лишнее освобождается с обычным отсчётом,
     * сначала самые новые чанки без прогрузки, в ленте строка. Отсчёт ставит только {@link #merged} (перепроверка 18.11,
     * пункт 3): сниженный оператором лимит или ушедший участник землю не отнимают, команда просто не может занимать новое.
     * Снятое в аренду не освобождается: оно вернётся хозяину по сроку.
     * Архив чистится от записей старше 7 дней.
     */
    public void overLimitTick() {
        long now = clock.getAsLong();
        if (data.pruneArchive(now - WEEK_MS)) {
            readFormer();
            hooks.accessChanged();
            hooks.dirty();
        }
        for (TeamLand land : data.lands().values()) {
            if (land.claimed() == 0 && land.overSince == 0) continue;
            int limit = limits(land.id).claims;
            int over = land.claimed() - limit;
            if (over <= 0) {
                if (land.overSince != 0) {
                    land.overSince = 0;
                    hooks.dirty();
                }
                continue;
            }
            if (land.overSince == 0 || now - land.overSince < WEEK_MS) continue;
            int total = over;
            for (String dim : data.dimensions()) {
                java.util.List<Claim> mine = new java.util.ArrayList<>();
                for (Claim c : data.claims(dim).values()) if (c.team().equals(land.id) && !c.releasing() && leaseOf(land.id, dim, c.pos()) == null) mine.add(c);
                mine.sort((a, b) -> a.force() != b.force() ? Boolean.compare(a.force(), b.force()) : Long.compare(b.at(), a.at()));
                LongList pick = new LongArrayList();
                for (int i = 0; i < mine.size() && pick.size() < over; i++) pick.add(mine.get(i).pos());
                over -= pick.size();
                if (!pick.isEmpty()) release(null, land.id, dim, pick, true);
                if (over <= 0) break;
            }
            land.overSince = 0;
            hooks.overLimitReleased(land.id, total - Math.max(0, over));
            hooks.dirty();
        }
    }

    // ---- передача и аренда участка (план, раздел 6 «Потом») ----

    /** Земля сервера ({@code /claims admin server}): постоянный UUID без команды RYSTeams. */
    public static final UUID SERVER_LAND = works.repka.ryscore.claims.ClaimsApi.SERVER_LAND;

    /** Самый долгий срок аренды в днях. */
    public static final int MAX_LEASE_DAYS = 365;

    /**
     * Передаёт чанки {@code chunks} команды {@code from} команде {@code to}: насовсем ({@code until} 0) или в аренду до
     * {@code until}. Берутся только чанки, которые ещё у {@code from} и не освобождаются; уже арендованные {@code from}
     * чужие чанки дальше не передаются. У получателя должно хватать лимита (иначе -1, ничего не меняется). Участок у
     * получателя получает имя {@code name}. Возвращает, сколько передано.
     */
    public int handOver(UUID from, UUID to, String dim, LongList chunks, long until, String name) {
        if (from.equals(to)) return 0;
        LongList take = new LongArrayList();
        for (long chunk : chunks) {
            Claim c = data.get(dim, chunk);
            if (c != null && c.team().equals(from) && !c.releasing() && leaseOf(from, dim, chunk) == null) take.add(chunk);
        }
        if (take.isEmpty()) return 0;
        if (data.claimed(to) + take.size() > limits(to).claims) return -1;
        Plot was = plotAt(dim, take.getLong(0));
        for (long chunk : take) {
            data.reassign(dim, chunk, to);
            data.clearPlot(dim, chunk);
            data.brought(dim, chunk, false);
        }
        if (until > 0) {
            net.minecraft.nbt.CompoundTag l = new net.minecraft.nbt.CompoundTag();
            l.putUUID("owner", from);
            l.putUUID("tenant", to);
            l.putString("dim", dim);
            l.putLongArray("chunks", take.toLongArray());
            l.putLong("until", until);
            l.putString("name", name);
            // настоящее имя (у безымянного пусто, в name тогда «Участок N») и свои права: вернутся с участком
            l.putString("was", was == null ? "" : was.name);
            if (was != null && was.rights != null) l.put("rights", was.rights.save());
            data.leases().add(l);
        }
        data.edited();
        trimForce(to, Map.of(dim, take));
        after(from, to, Map.of(dim, take));
        Claim first = data.get(dim, take.getLong(0));
        if (first != null && !name.isEmpty()) {
            Plot p = plot(to, first.plot());
            if (p != null && p.name.isEmpty()) renamePlot(null, to, p.id, name, true);
        }
        long days = until <= 0 ? 0 : Math.max(1, (until - clock.getAsLong() + 86_399_999L) / 86_400_000L);
        hooks.plotMoved(from, to, name, take.size(), (int) days);
        return take.size();
    }

    /** Запись аренды, в которой чанк сдан команде {@code tenant}, или null. */
    public net.minecraft.nbt.@Nullable CompoundTag leaseOf(UUID tenant, String dim, long chunk) {
        for (int i = 0; i < data.leases().size(); i++) {
            if (!(data.leases().get(i) instanceof net.minecraft.nbt.CompoundTag l)) continue;
            if (!l.hasUUID("tenant") || !l.getUUID("tenant").equals(tenant) || !dim.equals(l.getString("dim"))) continue;
            for (long c : l.getLongArray("chunks")) if (c == chunk) return l;
        }
        return null;
    }

    /** Аренды, где команда хозяин или арендатор. */
    public java.util.List<net.minecraft.nbt.CompoundTag> leases(UUID team) {
        java.util.List<net.minecraft.nbt.CompoundTag> out = new java.util.ArrayList<>();
        for (int i = 0; i < data.leases().size(); i++) {
            if (data.leases().get(i) instanceof net.minecraft.nbt.CompoundTag l && l.hasUUID("owner") && l.hasUUID("tenant")
                && (l.getUUID("owner").equals(team) || l.getUUID("tenant").equals(team))) out.add(l);
        }
        return out;
    }

    /** Арендатор возвращает участок раньше срока (стоит на нём). Возвращает, сколько чанков вернулось, или -1 (не аренда). */
    public int endLease(UUID tenant, String dim, long chunk) {
        net.minecraft.nbt.CompoundTag l = leaseOf(tenant, dim, chunk);
        if (l == null) return -1;
        return finishLease(l);
    }

    /** Раз в минуту: аренды со сроком в прошлом возвращают хозяину чанки, которые всё ещё у арендатора. */
    public void leaseTick() {
        long now = clock.getAsLong();
        for (int i = data.leases().size() - 1; i >= 0; i--) {
            if (data.leases().get(i) instanceof net.minecraft.nbt.CompoundTag l && l.getLong("until") <= now) finishLease(l);
        }
    }

    /**
     * Земля {@code from} перешла {@code into}: в записях аренды арендатор теперь {@code into}, при слиянии ({@code owner})
     * и хозяин. Иначе по сроку участок не вернулся бы: его команда уже не та, что в записи. Хозяин и арендатор стали одной
     * командой: участок дома, аренды больше нет.
     */
    private List<MovedLease> moveLeases(UUID from, UUID into, boolean owner) {
        List<MovedLease> out = new java.util.ArrayList<>();
        for (net.minecraft.nbt.CompoundTag l : leases(from)) {
            boolean asOwner = l.getUUID("owner").equals(from);
            // личный участок, который игрок сдал, остаётся его и в команде
            if (asOwner && !owner) continue;
            out.add(new MovedLease(l.copy(), l));
            l.putUUID(asOwner ? "owner" : "tenant", into);
            if (l.getUUID("owner").equals(l.getUUID("tenant"))) data.leases().removeIf(x -> x == l);
        }
        return out;
    }

    /**
     * Полученная земля не добавляет прогрузки сверх лимита {@code team}: на том, что не влезло, прогрузка снимается, сама
     * земля остаётся. Своя прогрузка команды не трогается. Возвращает, где снято.
     */
    private Map<String, LongList> trimForce(UUID team, Map<String, LongList> got) {
        Map<String, LongList> off = new LinkedHashMap<>();
        int limit = limits(team).force, n = 0;
        for (Map.Entry<String, LongList> e : got.entrySet()) {
            for (long chunk : e.getValue()) {
                if (data.forced(team) <= limit) break;
                Claim c = data.get(e.getKey(), chunk);
                if (c == null || !c.force() || !c.team().equals(team)) continue;
                data.setForce(c, false);
                off.computeIfAbsent(e.getKey(), d -> new LongArrayList()).add(chunk);
                n++;
            }
        }
        if (n > 0) hooks.forceTrimmed(team, n);
        return off;
    }

    private int finishLease(net.minecraft.nbt.CompoundTag l) {
        data.leases().remove(l);
        if (!l.hasUUID("owner") || !l.hasUUID("tenant")) return 0;
        UUID owner = l.getUUID("owner"), tenant = l.getUUID("tenant");
        String dim = l.getString("dim");
        // хозяина уже нет: участок освобождается вместе с его землёй, а позже, чем через неделю после распада, со своей неделей
        long gone = disbandedAt(owner), releaseAt = gone < 0 ? 0 : gone + WEEK_MS;
        if (gone >= 0 && releaseAt <= clock.getAsLong()) releaseAt = clock.getAsLong() + WEEK_MS;
        LongList back = new LongArrayList();
        for (long chunk : l.getLongArray("chunks")) {
            Claim c = data.get(dim, chunk);
            if (c == null || !c.team().equals(tenant)) continue;
            data.reassign(dim, chunk, owner);
            data.clearPlot(dim, chunk);
            // отсчёт освобождения (если был) снимается: чанк снова хозяина
            Claim now = data.get(dim, chunk);
            if (now != null && now.releasing()) keepOne(dim, chunk, now);
            if (now != null && releaseAt > 0) {
                data.setRelease(now, releaseAt);
                pending.computeIfAbsent(dim, d -> new LongOpenHashSet()).add(chunk);
            }
            back.add(chunk);
        }
        data.edited();
        hooks.dirty();
        if (!back.isEmpty()) {
            trimForce(owner, Map.of(dim, back));
            after(tenant, owner, Map.of(dim, back));
            restorePlot(owner, dim, back, l);
            hooks.plotMoved(tenant, owner, l.getString("name"), back.size(), -1);
        }
        return back.size();
    }

    /**
     * Участок, вернувшийся из аренды, получает прежнее имя (если земля не прилипла к участку, у которого имя уже есть) и свои
     * права. Права только участку, где нет другой земли: чужим для записи чанкам они не достаются.
     */
    private void restorePlot(UUID owner, String dim, LongList back, net.minecraft.nbt.CompoundTag l) {
        // записи до 0.2.17 настоящего имени не знают: берётся имя из предложения
        String name = l.contains("was") ? l.getString("was") : l.getString("name");
        Plot first = plotAt(dim, back.getLong(0));
        if (first != null && first.name.isEmpty() && !name.isEmpty()) renamePlot(null, owner, first.id, name, true);
        if (!l.contains("rights")) return;
        TeamLand land = data.landOrCreate(owner);
        Rights rights = Rights.load(l.getCompound("rights"), land.rights);
        LongOpenHashSet returned = new LongOpenHashSet(back);
        Set<Integer> seen = new HashSet<>();
        boolean changed = false;
        for (long chunk : back) {
            Plot p = plotAt(dim, chunk);
            if (p == null || p.rights != null || !seen.add(p.id) || !returned.containsAll(plotChunks(owner, p.id))) continue;
            p.rights = rights.copy();
            changed = true;
        }
        if (changed) accessEdited(owner);
    }

    /** Сколько дней до снятия земли по простою уходит предупреждение. */
    public static final int IDLE_WARN_DAYS = 7;

    /**
     * Раз в минуту: простой команды (план, раздел 6 «Потом»; разбор скептика 18.11, раздел 2.7). Последний вход участника
     * хранится в {@code lastSeen} (вход и каждая минута в сети); его нет (0), значит отсчёт начинается сейчас. После
     * {@code idleUnforceDays} снимается прогрузка, после {@code idleUnclaimDays} вся земля освобождается с обычным отсчётом,
     * за {@link #IDLE_WARN_DAYS} дней до этого в ленту команды уходит предупреждение. Земля FTB без пары в RYSTeams и
     * земля сервера не трогаются: войти за них некому.
     */
    public void idleTick() {
        Settings s = settings.get();
        if (s.idleUnforceDays <= 0 && s.idleUnclaimDays <= 0) return;
        long now = clock.getAsLong();
        for (TeamLand land : new java.util.ArrayList<>(data.lands().values())) {
            if (land.claimed() == 0 || land.legacyName != null) continue;
            if (land.lastSeen <= 0) {
                land.lastSeen = now;
                hooks.dirty();
                continue;
            }
            long idle = now - land.lastSeen;
            long day = 24L * 3600 * 1000;
            if (s.idleUnforceDays > 0 && idle >= s.idleUnforceDays * day && land.forced() > 0) {
                int n = 0;
                for (String dim : data.dimensions()) {
                    LongList forced = new LongArrayList();
                    for (Claim c : data.claims(dim).values()) if (c.team().equals(land.id) && c.force()) forced.add(c.pos());
                    if (!forced.isEmpty()) n += load(null, land.id, dim, forced, false, true).done;
                }
                if (n > 0) hooks.idle(land.id, "unforce", n, s.idleUnforceDays);
            }
            if (s.idleUnclaimDays <= 0) continue;
            long unclaimAt = s.idleUnclaimDays * day;
            if (!land.idleWarned && idle >= Math.max(0, unclaimAt - IDLE_WARN_DAYS * day) && idle < unclaimAt) {
                land.idleWarned = true;
                hooks.idle(land.id, "warn", land.claimed(), (int) Math.max(1, (unclaimAt - idle + day - 1) / day));
                hooks.dirty();
            }
            if (idle < unclaimAt) continue;
            int n = 0;
            for (String dim : data.dimensions()) {
                LongList mine = new LongArrayList();
                for (Claim c : data.claims(dim).values()) if (c.team().equals(land.id) && !c.releasing() && leaseOf(land.id, dim, c.pos()) == null) mine.add(c.pos());
                if (!mine.isEmpty()) n += release(null, land.id, dim, mine, true).done;
            }
            land.idleWarned = false;
            if (n > 0) hooks.idle(land.id, "unclaim", n, s.idleUnclaimDays);
            hooks.dirty();
        }
    }

    /**
     * Участник команды вошёл или в сети: простой сначала. Файл не помечается (разбор логики 19.11, раздел 5, пункт 6):
     * время входа пишется на диск раз в час, при выходе игрока и при остановке сервера ({@code ClaimsServer}); снятое
     * предупреждение о простое пишется сразу.
     */
    public void seen(UUID team) {
        TeamLand land = data.land(team);
        if (land == null) return;
        land.lastSeen = clock.getAsLong();
        if (land.idleWarned) {
            land.idleWarned = false;
            hooks.dirty();
        }
    }

    /** Слияние: вся земля и добавка уходящей команды переходит принимающей. Отмена в течение 30 секунд возвращает. */
    public void merged(UUID from, UUID into) {
        TeamLand src = data.land(from);
        int bc = src == null ? 0 : src.bonusClaims, bf = src == null ? 0 : src.bonusForce, forced = data.forced(from);
        ClaimData.PlotSnapshot fromPlots = data.plotSnapshot(from), intoPlots = data.plotSnapshot(into);
        var moved = data.transfer(from, into);
        merges.put(from, new Merge(into, moved, bc, bf, fromPlots, intoPlots, moveLeases(from, into, true), forced, trimForce(into, moved)));
        TeamLand dst = data.landOrCreate(into);
        if (dst.claimed() > limits(into).claims && dst.overSince == 0) dst.overSince = clock.getAsLong();
        after(from, into, moved);
    }

    public void mergeUndone(UUID from, UUID into) {
        Merge m = merges.remove(from);
        if (m == null || !m.into.equals(into)) return;
        Map<String, LongSet> own = new LinkedHashMap<>();
        m.chunks.forEach((dim, list) -> own.put(dim, new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet(list)));
        undoLeases(m, from, into, own);
        Map<String, LongList> back = new LinkedHashMap<>();
        for (Map.Entry<String, LongSet> e : own.entrySet()) {
            for (long chunk : e.getValue()) {
                // чанк, который за эти 30 секунд освободили и заняла третья команда, остаётся у неё (перепроверка 18.11, пункт 11)
                if (!into.equals(data.owner(e.getKey(), chunk))) continue;
                data.reassign(e.getKey(), chunk, from);
                // номер участка объединённой команды не годится, прежние вернёт снимок
                data.clearPlot(e.getKey(), chunk);
                back.computeIfAbsent(e.getKey(), d -> new LongArrayList()).add(chunk);
            }
        }
        // участки обеих команд как до слияния: номера и имена (перепроверка 18.11, пункт 12)
        data.landOrCreate(into).plots.keySet().removeIf(id -> !m.intoPlots.plots().containsKey(id) && isTransferredPlot(m, id));
        data.restorePlots(from, m.fromPlots);
        data.restorePlots(into, m.intoPlots);
        TeamLand dst = data.landOrCreate(into), src = data.landOrCreate(from);
        dst.bonusClaims -= m.bonusClaims;
        dst.bonusForce -= m.bonusForce;
        src.bonusClaims += m.bonusClaims;
        src.bonusForce += m.bonusForce;
        // прогрузка, которую сняло слияние, снова горит, но не больше, чем её было
        m.unforced.forEach((dim, list) -> {
            for (long chunk : list) {
                Claim c = data.get(dim, chunk);
                if (c != null && c.team().equals(from) && data.forced(from) < m.forced) data.setForce(c, true);
            }
        });
        after(into, from, back);
        // пересчёт принимающей и в измерениях, откуда ничего не вернулось: её участки тоже вернулись
        for (String dim : m.intoPlots.chunks().keySet()) if (!back.containsKey(dim)) plots(into, dim);
    }

    /**
     * Аренды как до слияния. {@code own}, земля уходящей команды, при этом уточняется: аренда, которая кончилась за эти
     * секунды, уже вернула участок объединённой команде, и он того, чьим был до слияния; а участок, сданный за эти секунды,
     * возвращается той из двух команд, чья это земля.
     */
    private void undoLeases(Merge m, UUID from, UUID into, Map<String, LongSet> own) {
        for (MovedLease x : m.leases) {
            UUID owner = x.before.getUUID("owner");
            boolean live = false;
            for (int i = 0; i < data.leases().size(); i++) live |= data.leases().get(i) == x.live;
            if (live) {
                x.live.putUUID("owner", owner);
                x.live.putUUID("tenant", x.before.getUUID("tenant"));
            } else if (x.live.getUUID("owner").equals(x.live.getUUID("tenant"))) {
                data.leases().add(x.before);
            } else {
                LongSet mine = own.computeIfAbsent(x.before.getString("dim"), d -> new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet());
                for (long chunk : x.before.getLongArray("chunks")) {
                    if (owner.equals(from)) mine.add(chunk);
                    else mine.remove(chunk);
                }
            }
        }
        for (net.minecraft.nbt.CompoundTag l : leases(into)) {
            LongSet mine = own.get(l.getString("dim"));
            if (mine == null || !l.getUUID("owner").equals(into) || l.getUUID("tenant").equals(from)) continue;
            LongList theirs = new LongArrayList(), ours = new LongArrayList();
            for (long chunk : l.getLongArray("chunks")) (mine.contains(chunk) ? theirs : ours).add(chunk);
            if (theirs.isEmpty()) continue;
            if (!ours.isEmpty()) {
                net.minecraft.nbt.CompoundTag rest = l.copy();
                rest.putLongArray("chunks", ours.toLongArray());
                data.leases().add(rest);
            }
            l.putUUID("owner", from);
            l.putLongArray("chunks", theirs.toLongArray());
        }
    }

    /** Участок принимающей, появившийся после слияния (номер не меньше снимка): это перенесённые участки уходящей, их убираем. */
    private static boolean isTransferredPlot(Merge m, int id) {
        return id >= m.intoPlots.nextPlot();
    }

    // ---- перенос игрока на новый UUID ({@link ClaimMove}) ----

    /**
     * Что записано за UUID игрока. {@code authored}: чанки, занятые им для команды; {@code records}: земля команды FTB без
     * пары и распавшихся команд, где он был участником.
     */
    public record Traces(int claims, int forced, int bonusClaims, int bonusForce, int trusted, int leases, int authored, int records) {
        public boolean none() {
            return equals(new Traces(0, 0, 0, 0, 0, 0, 0, 0));
        }
    }

    public Traces traces(UUID player) {
        var b = data.bonus(player);
        int trusted = 0, records = 0;
        for (TeamLand l : data.lands().values()) {
            if (l.trusted.contains(player)) trusted++;
            if (l.legacyMembers.contains(player) || player.equals(l.legacyOwner)) records++;
        }
        for (Map<UUID, String> were : former.values()) if (were.containsKey(player)) records++;
        return new Traces(data.claimed(player), data.forced(player), b == null ? 0 : b.claims, b == null ? 0 : b.force, trusted,
            leases(player).size(), data.authored(player), records);
    }

    /**
     * Всё, что записано за {@code from}, теперь за {@code to}. Земля и доступы только складываются, чужого не теряет никто.
     * Возвращает, на скольких чанках снята прогрузка: только если у нового была своя и вместе они выше его лимита.
     */
    public int movePlayer(UUID from, UUID to) {
        if (from.equals(to)) return 0;
        int ownForced = data.forced(to);
        data.moveBonus(from, to);
        data.reauthor(from, to);
        java.util.Set<UUID> touched = data.replaceMentions(from, to);
        Map<String, LongList> moved = data.movePersonal(from, to);
        moveLeases(from, to, true);
        for (net.minecraft.nbt.Tag x : data.archive()) {
            if (!(x instanceof net.minecraft.nbt.CompoundTag t)) continue;
            if (t.hasUUID("team") && t.getUUID("team").equals(from)) t.putUUID("team", to);
            net.minecraft.nbt.CompoundTag old = null, own = null;
            net.minecraft.nbt.ListTag members = t.getList("members", net.minecraft.nbt.Tag.TAG_COMPOUND);
            for (net.minecraft.nbt.Tag y : members) {
                if (!(y instanceof net.minecraft.nbt.CompoundTag m) || !m.hasUUID("id")) continue;
                if (m.getUUID("id").equals(from)) old = m;
                else if (m.getUUID("id").equals(to)) own = m;
            }
            if (old == null) continue;
            if (own != null) members.remove(own);
            old.putUUID("id", to);
        }
        readFormer();
        bypass.remove(from);
        int before = data.forced(to);
        if (ownForced > 0) trimForce(to, moved);
        after(from, to, moved);
        touched.add(to);
        touched.add(teams.teamOf(to));
        for (UUID team : touched) hooks.landChanged(team);
        hooks.accessChanged();
        return before - data.forced(to);
    }

    /**
     * Земля команды из одного, которую новый UUID оставляет при замене: {@code take} переходит команде переезжающего,
     * {@code claims} чанков, из них {@code forced} с прогрузкой; {@code freed} не влезли в лимит и освободятся, на
     * {@code unforced} прогрузка снимется, {@code returned} арендованных вернутся хозяевам.
     */
    public record Heritage(Map<String, LongList> take, int claims, int forced, int freed, int unforced, int returned) {
        public boolean none() {
            return claims == 0 && freed == 0 && returned == 0;
        }
    }

    /**
     * Что достанется команде {@code into} от команды {@code gone}. Ничего не меняет. Лимит как после переноса: у игрока
     * большая из двух личных добавок. Первыми идут участки с прогрузкой и большие, внутри участка чанки от середины.
     */
    public Heritage heritage(UUID gone, UUID into, UUID from, UUID to) {
        var a = data.bonus(from);
        var b = data.bonus(to);
        PlayerBonus both = new PlayerBonus(Math.max(a == null ? 0 : a.claims, b == null ? 0 : b.claims), Math.max(a == null ? 0 : a.force, b == null ? 0 : b.force));
        Limits limit = Limits.of(settings.get(), data.land(into), teams.members(into), teams.leader(into),
            id -> id.equals(from) || id.equals(to) ? both : data.bonus(id));
        int room = limit.claims - data.claimed(into), load = limit.force - data.forced(into), returned = 0, forced = 0;
        java.util.List<Claim> own = new java.util.ArrayList<>();
        for (String dim : data.dimensions()) {
            for (Claim c : data.claims(dim).values()) {
                if (!c.team().equals(gone)) continue;
                var lease = leaseOf(gone, dim, c.pos());
                if (lease != null) {
                    returned++;
                    // участок снят у самой принимающей команды: он вернётся ей раньше, чем придёт остальное
                    if (lease.getUUID("owner").equals(into)) {
                        room--;
                        if (c.force()) load--;
                    }
                } else if (!c.releasing()) {
                    own.add(c);
                    if (c.force()) forced++;
                }
            }
        }
        // участок: чанков, прогруженных, сумма x, сумма z
        Map<Integer, long[]> plots = new HashMap<>();
        for (Claim c : own) {
            long[] p = plots.computeIfAbsent(c.plot(), k -> new long[4]);
            p[0]++;
            if (c.force()) p[1]++;
            p[2] += Chunks.x(c.pos());
            p[3] += Chunks.z(c.pos());
        }
        java.util.function.ToDoubleFunction<Claim> far = c -> {
            long[] p = plots.get(c.plot());
            return Math.hypot(Chunks.x(c.pos()) - (double) p[2] / p[0], Chunks.z(c.pos()) - (double) p[3] / p[0]);
        };
        own.sort(java.util.Comparator.comparing((Claim c) -> plots.get(c.plot())[1] == 0)
            .thenComparing(c -> -plots.get(c.plot())[0]).thenComparing(Claim::plot).thenComparing(c -> !c.force())
            .thenComparingDouble(far).thenComparing(Claim::pos));
        Map<String, LongList> take = new LinkedHashMap<>();
        int claims = Math.max(0, Math.min(room, own.size())), taken = 0;
        for (Claim c : own.subList(0, claims)) {
            take.computeIfAbsent(c.dimension(), d -> new LongArrayList()).add(c.pos());
            if (c.force()) taken++;
        }
        taken = Math.max(0, Math.min(taken, load));
        return new Heritage(take, claims, taken, own.size() - claims, forced - taken, returned);
    }

    /**
     * Земля команды {@code gone}, которую игрок {@code to} оставил при замене, переходит команде {@code into} в пределах
     * лимита ({@link #heritage}); снятое в аренду возвращается хозяевам, сданное теперь сдаёт {@code into}. Остаток
     * освобождается, как при распаде команды: неделю защищён, {@code to} им пользуется, но прогрузки на нём нет.
     */
    public Heritage inherit(UUID gone, UUID into, UUID to, String name) {
        Heritage h = heritage(gone, into, to, to);
        for (net.minecraft.nbt.CompoundTag l : leases(gone)) if (l.getUUID("tenant").equals(gone)) finishLease(l);
        data.transferPart(gone, into, h.take);
        moveLeases(gone, into, true);
        trimForce(into, h.take);
        after(gone, into, h.take);
        for (String dim : data.dimensions()) {
            for (Claim c : data.claims(dim).values()) if (c.team().equals(gone)) data.setForce(c, false);
        }
        leaving.put(gone, new LinkedHashMap<>(Map.of(to, Rights.LEADER)));
        disbanded(gone, name);
        accessEdited(into);
        return h;
    }

    private void after(UUID from, UUID to, Map<String, LongList> moved) {
        moved.forEach((dim, list) -> {
            plots(from, dim);
            plots(to, dim);
            hooks.released(from, dim, list);
            hooks.claimed(to, dim, list);
        });
        hooks.forceChanged(from);
        hooks.forceChanged(to);
        hooks.dirty();
    }
}
