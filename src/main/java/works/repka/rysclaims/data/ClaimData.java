package works.repka.rysclaims.data;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

/**
 * Вся земля мира в памяти: на измерение {@link Long2ObjectOpenHashMap} чанков, на команду её запись и счётчики, личные
 * добавки игроков. Без игры: файл и {@code SavedData} это {@code ClaimSavedData}, сюда приходит только {@link CompoundTag}.
 *
 * <p>Формат {@code rysclaims.dat} (план, раздел 9.2), {@code v: 1}:
 * <pre>
 * v, edits
 * ids: [uuid…]                       команды по номерам, на них ссылается поле team у чанка
 * teams: { uuid: { bonusClaims, bonusForce, lastSeen, loadMode, loadHours, visibility, rights, flags, trusted,
 *                  machineNames, legacy?, plots: [ { id, name, dim } ], nextPlot } }
 * claims: { измерение: [ { pos, team, by?, brought?, at, plot, force, releaseAt } ] }
 * players: { uuid: { bonusClaims, bonusForce } }
 * archive: [ { team, name, at, chunks, members?: [ { id, role, told? } ] } ]   распавшиеся команды (0.2; members с 0.2.15)
 * leases: [ { owner, tenant, dim, chunks, until, name } ]   участки в аренде (0.0.42)
 * </pre>
 */
public final class ClaimData {
    public static final int VERSION = 1;

    private final Map<String, Long2ObjectOpenHashMap<Claim>> dims = new LinkedHashMap<>();
    private final Map<UUID, TeamLand> teams = new LinkedHashMap<>();
    private final Map<UUID, PlayerBonus> players = new LinkedHashMap<>();
    private ListTag archive = new ListTag();
    /** Участки в аренде: хозяин, арендатор, измерение, чанки, срок, имя участка. */
    private ListTag leases = new ListTag();
    /** «Дом» летающей постройки Sable: UUID подуровня → команда земли, где её собрали (план, раздел 11, строка 34). */
    private final Map<UUID, UUID> homes = new LinkedHashMap<>();
    private Rights defaults;
    /** Сколько правок земли было: откат переезда сверяет это число. */
    private long edits;
    private Changes changes = Changes.NONE;

    /** Кто слушает правки чанков: рассылка клиентам ({@code server.ClaimSync}). Зовётся сразу после правки. */
    public interface Changes {
        Changes NONE = new Changes() {
            @Override
            public void chunk(String dimension, long chunk) {}

            @Override
            public void all() {}
        };

        /** Чанк занят, освобождён, передан, у него сменилась прогрузка или отсчёт. */
        void chunk(String dimension, long chunk);

        /** Поменялось всё сразу (переезд, откат). */
        void all();
    }

    public void listen(@Nullable Changes listener) {
        this.changes = listener == null ? Changes.NONE : listener;
    }

    public ClaimData(Rights defaults) {
        this.defaults = defaults.copy();
    }

    /** Права, которые получает новая команда. */
    public void defaults(Rights rights) {
        this.defaults = rights.copy();
    }

    // ---- чтение ----

    public @Nullable Claim get(String dimension, long chunk) {
        Long2ObjectOpenHashMap<Claim> map = dims.get(dimension);
        return map == null ? null : map.get(chunk);
    }

    public @Nullable UUID owner(String dimension, long chunk) {
        Claim c = get(dimension, chunk);
        return c == null ? null : c.team;
    }

    /** Есть ли в измерении хоть одна земля: дешёвый выход для проверок. */
    public boolean anyIn(String dimension) {
        Long2ObjectOpenHashMap<Claim> map = dims.get(dimension);
        return map != null && !map.isEmpty();
    }

    /** Чанки измерения, только для чтения. */
    public Long2ObjectMap<Claim> claims(String dimension) {
        Long2ObjectOpenHashMap<Claim> map = dims.get(dimension);
        return map == null ? Long2ObjectMaps.emptyMap() : Long2ObjectMaps.unmodifiable(map);
    }

    public List<String> dimensions() {
        return List.copyOf(dims.keySet());
    }

    /** Команда-дом подуровня Sable или null. */
    public @Nullable UUID home(UUID subLevel) {
        return homes.get(subLevel);
    }

    /** Запоминает дом подуровня; null забывает. */
    public void home(UUID subLevel, @Nullable UUID team) {
        if (team == null) homes.remove(subLevel);
        else homes.put(subLevel, team);
    }

    public Map<UUID, UUID> homes() {
        return Collections.unmodifiableMap(homes);
    }

    public @Nullable TeamLand land(UUID team) {
        return teams.get(team);
    }

    public Map<UUID, TeamLand> lands() {
        return Collections.unmodifiableMap(teams);
    }

    public @Nullable PlayerBonus bonus(UUID player) {
        return players.get(player);
    }

    public Map<UUID, PlayerBonus> bonuses() {
        return Collections.unmodifiableMap(players);
    }

    public int claimed(UUID team) {
        TeamLand l = teams.get(team);
        return l == null ? 0 : l.claimed;
    }

    public int forced(UUID team) {
        TeamLand l = teams.get(team);
        return l == null ? 0 : l.forced;
    }

    public boolean isEmpty() {
        for (Long2ObjectOpenHashMap<Claim> map : dims.values()) if (!map.isEmpty()) return false;
        return true;
    }

    public int total() {
        int n = 0;
        for (Long2ObjectOpenHashMap<Claim> map : dims.values()) n += map.size();
        return n;
    }

    public long edits() {
        return edits;
    }

    // ---- правка ----

    public TeamLand landOrCreate(UUID team) {
        return teams.computeIfAbsent(team, id -> new TeamLand(id, defaults));
    }

    public PlayerBonus bonusOrCreate(UUID player) {
        return players.computeIfAbsent(player, id -> new PlayerBonus(0, 0));
    }

    /** Занимает чанк, если он свободен. Чужое не перезаписывает: тогда null. */
    public @Nullable Claim put(String dimension, long chunk, UUID team, @Nullable UUID by, long at) {
        Long2ObjectOpenHashMap<Claim> map = dims.computeIfAbsent(dimension, d -> new Long2ObjectOpenHashMap<>());
        if (map.containsKey(chunk)) return null;
        Claim c = new Claim(dimension, chunk, team, by, at);
        map.put(chunk, c);
        landOrCreate(team).claimed++;
        changes.chunk(dimension, chunk);
        return c;
    }

    public @Nullable Claim remove(String dimension, long chunk) {
        Long2ObjectOpenHashMap<Claim> map = dims.get(dimension);
        if (map == null) return null;
        Claim c = map.remove(chunk);
        if (c == null) return null;
        TeamLand l = landOrCreate(c.team);
        l.claimed--;
        if (c.force) l.forced--;
        if (map.isEmpty()) dims.remove(dimension);
        changes.chunk(dimension, chunk);
        return c;
    }

    public void setForce(Claim c, boolean on) {
        if (c.force == on) return;
        c.force = on;
        landOrCreate(c.team).forced += on ? 1 : -1;
        changed(c);
    }

    public void setRelease(Claim c, long releaseAt) {
        boolean was = c.releasing();
        c.releaseAt = releaseAt;
        if (was != c.releasing()) changed(c);
    }

    private void changed(Claim c) {
        changes.chunk(c.dimension, c.pos);
    }

    /** Отдаёт всю землю команды {@code from} команде {@code to} вместе с добавкой команды. Возвращает чанки по измерениям. */
    public Map<String, LongList> transfer(UUID from, UUID to) {
        return transfer(from, to, null);
    }

    /**
     * То же; участки уходящей команды переходят под новыми номерами с теми же именами, {@code plotMap} (если не null)
     * получает пары «новый номер → старый» для отмены.
     */
    public Map<String, LongList> transfer(UUID from, UUID to, @Nullable Map<Integer, Integer> plotMap) {
        Map<String, LongList> moved = new LinkedHashMap<>();
        if (from.equals(to)) return moved;
        TeamLand src = teams.get(from);
        Map<Integer, Integer> remap = new HashMap<>();
        if (src != null && !src.plots.isEmpty()) {
            TeamLand dst = landOrCreate(to);
            for (Plot p : src.plots.values()) {
                int id = dst.nextPlot++;
                dst.plots.put(id, p.copy(id));
                remap.put(p.id, id);
                if (plotMap != null) plotMap.put(id, p.id);
            }
            src.plots.clear();
        }
        for (Map.Entry<String, Long2ObjectOpenHashMap<Claim>> e : dims.entrySet()) {
            LongList list = new LongArrayList();
            for (Long2ObjectMap.Entry<Claim> c : e.getValue().long2ObjectEntrySet()) {
                if (c.getValue().team.equals(from)) list.add(c.getLongKey());
            }
            for (long chunk : list) {
                reassign(e.getKey(), chunk, to);
                Claim c = e.getValue().get(chunk);
                if (c != null) c.plot = remap.getOrDefault(c.plot, 0);
            }
            if (!list.isEmpty()) moved.put(e.getKey(), list);
        }
        if (src != null) {
            TeamLand dst = landOrCreate(to);
            dst.bonusClaims += src.bonusClaims;
            dst.bonusForce += src.bonusForce;
            src.bonusClaims = 0;
            src.bonusForce = 0;
        }
        return moved;
    }

    // ---- перенос игрока на новый UUID ----

    /** Чанков, которые игрок занял не для себя: в них он только записан. */
    public int authored(UUID player) {
        int n = 0;
        for (Long2ObjectOpenHashMap<Claim> dim : dims.values()) {
            for (Claim c : dim.values()) if (player.equals(c.by) && !player.equals(c.team)) n++;
        }
        return n;
    }

    /** У чанков игрока новый автор: по нему ушедший забирает принесённое в команду. */
    public void reauthor(UUID from, UUID to) {
        for (Long2ObjectOpenHashMap<Claim> dim : dims.values()) {
            for (Claim c : dim.values()) {
                if (!from.equals(c.by)) continue;
                c.by = to;
                changed(c);
            }
        }
    }

    /**
     * Личная земля игрока переходит на его новый UUID ({@link #transfer}) вместе с настройками. Есть у нового своя земля
     * или свои настройки: они остаются, а права старого уходят на его участки, иначе сундуки открылись бы по чужой таблице.
     */
    public Map<String, LongList> movePersonal(UUID from, UUID to) {
        TeamLand src = teams.get(from), had = teams.get(to);
        if (src == null) return Map.of();
        boolean fresh = had == null || !had.worthSaving(defaults);
        if (!fresh && !src.rights.equals(had.rights)) {
            for (Plot p : src.plots.values()) if (p.rights == null) p.rights = src.rights.copy();
        }
        Map<String, LongList> moved = transfer(from, to);
        TeamLand dst = landOrCreate(to);
        if (fresh) {
            dst.rights = src.rights.copy();
            for (TeamLand.Flag f : TeamLand.Flag.values()) dst.flag(f, src.flag(f));
            dst.loadMode = src.loadMode;
            dst.loadHours = src.loadHours;
            dst.visibility = src.visibility;
            dst.logFeed = src.logFeed;
            dst.logToast = src.logToast;
            dst.overSince = src.overSince;
            dst.idleWarned = src.idleWarned;
        }
        dst.lastSeen = Math.max(dst.lastSeen, src.lastSeen);
        dst.trusted.addAll(src.trusted);
        dst.trusted.remove(to);
        for (String n : src.machineNames) if (!dst.machineNames.contains(n)) dst.machineNames.add(n);
        teams.remove(from);
        return moved;
    }

    /**
     * Часть земли {@code from} переходит {@code to}: участки под новыми номерами с теми же именами и своими правами, добавка
     * команды и остальные чанки остаются.
     */
    public void transferPart(UUID from, UUID to, Map<String, LongList> chunks) {
        TeamLand src = landOrCreate(from), dst = landOrCreate(to);
        Map<Integer, Integer> remap = new HashMap<>();
        chunks.forEach((dim, list) -> {
            for (long chunk : list) {
                Claim old = get(dim, chunk);
                if (old == null || !old.team.equals(from)) continue;
                Plot p = src.plots.get(old.plot);
                int id = p == null ? 0 : remap.computeIfAbsent(p.id, k -> {
                    int next = dst.nextPlot++;
                    dst.plots.put(next, p.copy(next));
                    return next;
                });
                reassign(dim, chunk, to);
                get(dim, chunk).plot = id;
            }
        });
        homes.replaceAll((sub, team) -> team.equals(from) ? to : team);
    }

    /** Личная добавка: большая из двух, а не сумма: оператор мог уже выдать её новому вручную. */
    public void moveBonus(UUID from, UUID to) {
        PlayerBonus old = players.remove(from);
        if (old == null) return;
        PlayerBonus b = bonusOrCreate(to);
        b.claims = Math.max(b.claims, old.claims);
        b.force = Math.max(b.force, old.force);
        b.keepPersonal |= old.keepPersonal;
        b.askedAt = Math.max(b.askedAt, old.askedAt);
    }

    /** Игрок в списках чужой земли (доверенные, участники команды FTB) и дома построек Sable. Возвращает земли, где он был. */
    public java.util.Set<UUID> replaceMentions(UUID from, UUID to) {
        java.util.Set<UUID> out = new java.util.LinkedHashSet<>();
        for (TeamLand l : teams.values()) {
            boolean hit = replace(l.trusted, from, to) | replace(l.legacyMembers, from, to);
            if (from.equals(l.legacyOwner)) {
                l.legacyOwner = to;
                hit = true;
            }
            if (hit) out.add(l.id);
        }
        homes.replaceAll((sub, team) -> team.equals(from) ? to : team);
        return out;
    }

    private static boolean replace(java.util.Set<UUID> set, UUID from, UUID to) {
        if (!set.contains(from)) return false;
        List<UUID> all = new ArrayList<>(set);
        set.clear();
        for (UUID id : all) set.add(id.equals(from) ? to : id);
        return true;
    }

    /** Снимок участков команды: таблица участков и номер участка у каждого её чанка (для отмены слияния). */
    public record PlotSnapshot(Map<Integer, Plot> plots, int nextPlot, Map<String, it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap> chunks) {}

    public PlotSnapshot plotSnapshot(UUID team) {
        TeamLand land = teams.get(team);
        Map<Integer, Plot> plots = land == null ? Map.of() : new LinkedHashMap<>(land.plots);
        Map<String, it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap> chunks = new HashMap<>();
        for (Map.Entry<String, Long2ObjectOpenHashMap<Claim>> e : dims.entrySet()) {
            for (Claim c : e.getValue().values()) {
                if (c.team.equals(team)) chunks.computeIfAbsent(e.getKey(), d -> new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap()).put(c.pos, c.plot);
            }
        }
        return new PlotSnapshot(plots, land == null ? 1 : land.nextPlot, chunks);
    }

    /**
     * Возвращает участки по снимку (отмена слияния, перепроверка 18.11, пункт 12): участки снимка снова в таблице команды
     * с прежними номерами и именами, чанки команды из снимка получают прежние номера. Участки, созданные после снимка,
     * остаются; пересчёт ({@code Plots.rebuild}) потом сам разберётся с тем, что изменилось с тех пор.
     */
    public void restorePlots(UUID team, PlotSnapshot snap) {
        TeamLand land = landOrCreate(team);
        for (Plot p : snap.plots().values()) land.plots.put(p.id, p.copy(p.id));
        land.nextPlot = Math.max(land.nextPlot, snap.nextPlot());
        for (Map.Entry<String, it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap> e : snap.chunks().entrySet()) {
            Long2ObjectOpenHashMap<Claim> map = dims.get(e.getKey());
            if (map == null) continue;
            for (it.unimi.dsi.fastutil.longs.Long2IntMap.Entry x : e.getValue().long2IntEntrySet()) {
                Claim c = map.get(x.getLongKey());
                if (c != null && c.team.equals(team)) c.plot = x.getIntValue();
            }
        }
    }

    /** Чанк без участка: пересчёт даст ему номер своей команды (чужой номер после «забрать» не годится). */
    public void clearPlot(String dimension, long chunk) {
        Long2ObjectOpenHashMap<Claim> map = dims.get(dimension);
        Claim c = map == null ? null : map.get(chunk);
        if (c != null) c.plot = 0;
    }

    /** Пометка «принесён из личной земли» ({@link Claim#brought}). */
    public void brought(String dimension, long chunk, boolean on) {
        Long2ObjectOpenHashMap<Claim> map = dims.get(dimension);
        Claim c = map == null ? null : map.get(chunk);
        if (c != null) c.brought = on;
    }

    /** Переписывает чанк на другую команду, сохраняя время, прогрузку и отсчёт. */
    public void reassign(String dimension, long chunk, UUID team) {
        Long2ObjectOpenHashMap<Claim> map = dims.get(dimension);
        Claim old = map == null ? null : map.get(chunk);
        if (old == null || old.team.equals(team)) return;
        Claim c = new Claim(dimension, chunk, team, old.by, old.at);
        c.brought = old.brought;
        c.plot = old.plot;
        c.force = old.force;
        c.releaseAt = old.releaseAt;
        map.put(chunk, c);
        TeamLand src = landOrCreate(old.team), dst = landOrCreate(team);
        src.claimed--;
        dst.claimed++;
        if (old.force) {
            src.forced--;
            dst.forced++;
        }
        changes.chunk(dimension, chunk);
    }

    /** Заменяет всё содержимое посчитанной базой: переезд кладёт её одним шагом. Счётчик правок не меняется. */
    public void replaceWith(ClaimData other) {
        dims.clear();
        dims.putAll(other.dims);
        teams.clear();
        teams.putAll(other.teams);
        players.clear();
        players.putAll(other.players);
        archive = other.archive.copy();
        leases = other.leases.copy();
        homes.clear();
        homes.putAll(other.homes);
        changes.all();
    }

    /** Пустая база: откат переезда. Счётчик правок не меняется. */
    public void clear() {
        dims.clear();
        teams.clear();
        players.clear();
        archive = new ListTag();
        leases = new ListTag();
        homes.clear();
        changes.all();
    }

    /** Запись архива: распавшаяся команда (план, раздел 8), хранится 7 дней. */
    public void archive(CompoundTag entry) {
        archive.add(entry);
    }

    public ListTag archive() {
        return archive;
    }

    /** Участки в аренде (записи как есть, правит сервис). */
    public ListTag leases() {
        return leases;
    }

    /**
     * Убирает из архива записи старше {@code border} (мс от эпохи). Запись команды, чей участок ещё в аренде или чья земля
     * ещё освобождается, ждёт: по ней видно, что хозяина больше нет и кому земля пока открыта.
     */
    public boolean pruneArchive(long border) {
        return archive.removeIf(t -> t instanceof CompoundTag c && c.getLong("at") < border && !(c.hasUUID("team") && waits(c.getUUID("team"))));
    }

    /** Сдан ли участок команды или освобождается ли ещё её земля. */
    private boolean waits(UUID team) {
        for (Tag t : leases) if (t instanceof CompoundTag l && l.hasUUID("owner") && l.getUUID("owner").equals(team)) return true;
        for (Long2ObjectOpenHashMap<Claim> dim : dims.values()) {
            for (Claim c : dim.values()) if (c.team.equals(team) && c.releasing()) return true;
        }
        return false;
    }

    /** Отмечает правку земли игроком или оператором (не переездом). */
    public void edited() {
        edits++;
    }

    // ---- NBT ----

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("v", VERSION);
        tag.putLong("edits", edits);
        Map<UUID, Integer> index = new HashMap<>();
        ListTag ids = new ListTag();
        CompoundTag claims = new CompoundTag();
        for (Map.Entry<String, Long2ObjectOpenHashMap<Claim>> e : dims.entrySet()) {
            ListTag list = new ListTag();
            for (Long2ObjectMap.Entry<Claim> x : e.getValue().long2ObjectEntrySet()) {
                Claim c = x.getValue();
                int team = index.computeIfAbsent(c.team, u -> {
                    ids.add(StringTag.valueOf(u.toString()));
                    return ids.size() - 1;
                });
                CompoundTag t = new CompoundTag();
                t.putLong("pos", x.getLongKey());
                t.putInt("team", team);
                if (c.by != null) t.putUUID("by", c.by);
                if (c.brought) t.putBoolean("brought", true);
                t.putLong("at", c.at);
                t.putInt("plot", c.plot);
                t.putBoolean("force", c.force);
                t.putLong("releaseAt", c.releaseAt);
                list.add(t);
            }
            if (!list.isEmpty()) claims.put(e.getKey(), list);
        }
        tag.put("ids", ids);
        CompoundTag t = new CompoundTag();
        for (TeamLand land : teams.values()) if (land.worthSaving(defaults)) t.put(land.id.toString(), land.save());
        tag.put("teams", t);
        tag.put("claims", claims);
        CompoundTag p = new CompoundTag();
        for (Map.Entry<UUID, PlayerBonus> e : players.entrySet()) {
            if (e.getValue().isEmpty()) continue;
            CompoundTag b = new CompoundTag();
            b.putInt("bonusClaims", e.getValue().claims);
            b.putInt("bonusForce", e.getValue().force);
            if (e.getValue().keepPersonal) b.putBoolean("keepPersonal", true);
            if (e.getValue().askedAt != 0) {
                b.putLong("askedAt", e.getValue().askedAt);
                b.putBoolean("asked", true); // его читают версии до 0.2.18
            }
            p.put(e.getKey().toString(), b);
        }
        tag.put("players", p);
        tag.put("archive", archive.copy());
        if (!leases.isEmpty()) tag.put("leases", leases.copy());
        if (!homes.isEmpty()) {
            ListTag h = new ListTag();
            homes.forEach((sub, team) -> {
                CompoundTag one = new CompoundTag();
                one.putUUID("sub", sub);
                one.putUUID("team", team);
                h.add(one);
            });
            tag.put("homes", h);
        }
        return tag;
    }

    /** Читает файл. Версия новее известной это ошибка: старый мод не должен затереть новый формат. */
    public static ClaimData load(CompoundTag tag, Rights defaults) {
        int v = tag.getInt("v");
        if (v > VERSION) throw new IllegalStateException("rysclaims.dat version " + v + " is newer than the mod (" + VERSION + ")");
        ClaimData data = new ClaimData(defaults);
        data.edits = tag.getLong("edits");
        CompoundTag teams = tag.getCompound("teams");
        for (String key : teams.getAllKeys()) {
            UUID id = uuid(key);
            if (id != null) data.teams.put(id, TeamLand.load(id, teams.getCompound(key), defaults));
        }
        List<UUID> ids = new ArrayList<>();
        for (Tag x : tag.getList("ids", Tag.TAG_STRING)) ids.add(uuid(x.getAsString()));
        CompoundTag claims = tag.getCompound("claims");
        for (String dim : claims.getAllKeys()) {
            for (Tag x : claims.getList(dim, Tag.TAG_COMPOUND)) {
                CompoundTag t = (CompoundTag) x;
                int i = t.getInt("team");
                UUID team = i >= 0 && i < ids.size() ? ids.get(i) : null;
                if (team == null) continue;
                Claim c = data.put(dim, t.getLong("pos"), team, t.hasUUID("by") ? t.getUUID("by") : null, t.getLong("at"));
                if (c == null) continue;
                c.plot = t.getInt("plot");
                c.brought = t.getBoolean("brought");
                data.setForce(c, t.getBoolean("force"));
                c.releaseAt = t.getLong("releaseAt");
            }
        }
        CompoundTag players = tag.getCompound("players");
        for (String key : players.getAllKeys()) {
            UUID id = uuid(key);
            if (id == null) continue;
            CompoundTag b = players.getCompound(key);
            PlayerBonus pb = new PlayerBonus(b.getInt("bonusClaims"), b.getInt("bonusForce"));
            pb.keepPersonal = b.getBoolean("keepPersonal");
            // до 0.2.18 было одно «спрошен навсегда»: такой игрок услышит вопрос ещё раз
            pb.askedAt = b.getLong("askedAt");
            data.players.put(id, pb);
        }
        data.archive = tag.getList("archive", Tag.TAG_COMPOUND).copy();
        data.leases = tag.getList("leases", Tag.TAG_COMPOUND).copy();
        for (Tag x : tag.getList("homes", Tag.TAG_COMPOUND)) {
            CompoundTag t = (CompoundTag) x;
            if (t.hasUUID("sub") && t.hasUUID("team")) data.homes.put(t.getUUID("sub"), t.getUUID("team"));
        }
        return data;
    }

    private static @Nullable UUID uuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
