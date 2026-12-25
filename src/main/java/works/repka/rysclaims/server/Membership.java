package works.repka.rysclaims.server;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import works.repka.ryscore.team.TeamsApi;
import works.repka.rysclaims.net.ClaimsNet;

/**
 * Земля при событиях команды (план, раздел 8, этап З11): вопрос о личной земле при вступлении (макет {@code 45}),
 * «Забрать свои чанки» при уходе, предпросмотр слияния. Вопросы уходят игроку уведомлением с двумя кнопками
 * ({@code Question}), ответ приходит пакетом {@code Answer}; без мода на клиенте те же ответы дают команды
 * {@code /claims personal give|keep} и {@code /claims take}.
 */
public final class Membership {
    public static final int JOIN = 0, LEAVE = 1;

    /** Кто откуда ушёл и когда: забрать свои чанки можно час. */
    private record Left(UUID team, long at) {}

    private static final Map<UUID, Left> LEFT = new HashMap<>();

    private Membership() {}

    /** Игрок вступил: спросить о личной земле, если она есть. */
    static void joined(UUID team, UUID player) {
        LEFT.remove(player);
        if (ClaimsServer.running()) {
            var b = ClaimsServer.service().data().bonus(player);
            if (b != null) b.askedAt = 0;
        }
        ask(player, true);
    }

    /**
     * Вход в игру: вопрос о личной земле, если игрок не ответил, не чаще раза в сутки (25.12: закрытый по времени вопрос
     * пропадал навсегда). «Оставить себе» запоминается. Отдать землю можно и без вопроса: кнопка в панели земли и
     * {@code /claims personal give}.
     */
    static void login(ServerPlayer p) {
        ask(p.getUUID(), false);
        ClaimService s = ClaimsServer.service();
        s.leavingLand(p.getUUID(), true).forEach((team, days) -> landLeaves(s, p, team, days));
    }

    /** Игрок перенесён на новый UUID: «Забрать свои чанки» остаётся за ним. */
    static void moved(UUID from, UUID to) {
        Left l = LEFT.remove(from);
        if (l != null) LEFT.put(to, l);
    }

    /** Команда распалась: каждому бывшему участнику в сети, сколько ещё земля открыта для него. Остальные узнают при входе. */
    static void landLeaves(UUID team) {
        ClaimService s = ClaimsServer.service();
        MinecraftServer server = ClaimsServer.server();
        if (server == null) return;
        for (UUID id : s.formerMembers(team)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            Integer days = p == null ? null : s.leavingLand(id, false).get(team);
            if (days != null) landLeaves(s, p, team, days);
        }
    }

    private static void landLeaves(ClaimService s, ServerPlayer p, UUID team, int days) {
        p.sendSystemMessage(Msg.t("gone.land", "The land of %s will be free in %s days: take your things by then, or claim it again after that", name(s, team), days));
    }

    /** @param joined только что вступил: спросить, даже если отдать сейчас некуда, иначе он не узнает, почему земля закрыта */
    private static void ask(UUID player, boolean joined) {
        if (!ClaimsServer.running()) return;
        ClaimService s = ClaimsServer.service();
        if (!s.askPersonal(player)) return;
        MinecraftServer server = ClaimsServer.server();
        ServerPlayer p = server == null ? null : server.getPlayerList().getPlayer(player);
        if (p == null) return;
        UUID team = s.teams().teamOf(player);
        int n = s.data().claimed(player);
        boolean fits = s.personalFits(team, player);
        // места нет: ответить «да» нельзя, каждый день об этом не напоминаем, вопрос придёт, когда место появится
        if (!fits && !joined) return;
        s.askedPersonal(player);
        if (ClaimsNet.accepts(p)) ClaimsNet.send(p, new ClaimsNet.Question(JOIN, n, fits, Commands.teamName(s, team).getString(), "", 0));
        else p.sendSystemMessage(Msg.t("personal.ask", "You have personal land: %s chunks. /claims personal give gives it to the team, /claims personal keep keeps it", n));
    }

    /** Игрок ушёл: предложить забрать чанки, которые он принёс. */
    /** Вопросы «забрать свои чанки», отложенные до конца тика: при роспуске RYSTeams зовёт {@code onLeft} раньше {@code onDisbanded}. */
    private static final java.util.List<UUID[]> ASK = new java.util.ArrayList<>();
    /** Имя команды, пока она есть: при роспуске {@code onDisbanded} приходит уже после удаления команды. */
    private static final Map<UUID, String> NAMES = new HashMap<>();

    static void left(UUID team, UUID player) {
        if (!ClaimsServer.running() || team.equals(player)) return;
        ClaimService s = ClaimsServer.service();
        NAMES.put(team, Commands.teamName(s, team).getString());
        s.left(team, player);
        int n = 0;
        for (var l : s.broughtBy(team, player).values()) n += l.size();
        if (n == 0) return;
        LEFT.put(player, new Left(team, System.currentTimeMillis()));
        ASK.add(new UUID[] {team, player});
    }

    /**
     * Команда распалась (перепроверка 18.11, пункт 13): вопросов «забрать» её участникам нет, вся её земля и так
     * освобождается неделю. Возвращает имя команды, запомненное до удаления (или null).
     */
    static String disbanded(UUID team) {
        ASK.removeIf(a -> a[0].equals(team));
        LEFT.values().removeIf(l -> l.team().equals(team));
        return NAMES.get(team);
    }

    /** Имя команды для ленты: распавшуюся в этом тике или на этой неделе RYSTeams уже не знает. */
    static Component name(ClaimService s, UUID team) {
        String gone = NAMES.get(team);
        if (gone == null) gone = s.disbandedName(team);
        return gone == null ? Commands.teamName(s, team) : Component.literal(gone);
    }

    /** Конец тика: отложенные вопросы уходят игрокам. */
    static void flush() {
        if (!NAMES.isEmpty()) {
            NAMES.clear();
            if (ClaimsServer.running()) ClaimsServer.service().forgetLeaving();
        }
        if (ASK.isEmpty()) return;
        java.util.List<UUID[]> list = new java.util.ArrayList<>(ASK);
        ASK.clear();
        if (!ClaimsServer.running()) return;
        for (UUID[] a : list) ask(a[0], a[1]);
    }

    private static void ask(UUID team, UUID player) {
        ClaimService s = ClaimsServer.service();
        int n = 0;
        for (var l : s.broughtBy(team, player).values()) n += l.size();
        if (n == 0) return;
        MinecraftServer server = ClaimsServer.server();
        ServerPlayer p = server == null ? null : server.getPlayerList().getPlayer(player);
        if (p == null) return;
        if (ClaimsNet.accepts(p)) ClaimsNet.send(p, new ClaimsNet.Question(LEAVE, n, true, Commands.teamName(s, team).getString(), "", 0));
        else p.sendSystemMessage(Msg.t("take.ask", "You brought %s chunks to the team. /claims take takes them back within an hour", n));
    }

    /** Ответ игрока на вопрос (кнопка уведомления или команда). Возвращает строку итога для игрока. */
    public static Component answer(UUID player, int kind, boolean yes) {
        ClaimService s = ClaimsServer.service();
        if (kind == JOIN) {
            if (!s.personalPending(player) && s.data().claimed(player) == 0) return Msg.t("personal.none", "You have no personal land");
            if (!yes) {
                s.keepPersonal(player);
                return Msg.t("personal.kept", "Your land stays personal; nobody can change it while you are in a team");
            }
            UUID team = s.teams().teamOf(player);
            int n = s.data().claimed(player);
            if (!s.joined(team, player)) return Msg.t("personal.no_room", "The team has no room for %s more chunks", n);
            ClaimSync.touch(team);
            Feed.post(team, Component.translatableWithFallback("rysclaims.feed.gave", "%s gave personal land to the team: %s chunks",
                Commands.playerName(ClaimsServer.server(), player), n), false);
            return Msg.t("personal.given", "Personal land given to the team: %s chunks", n);
        }
        Left l = LEFT.get(player);
        if (!yes || l == null || System.currentTimeMillis() - l.at > ClaimService.TAKE_MS) {
            LEFT.remove(player);
            return Msg.t("take.none", "Nothing to take back");
        }
        LEFT.remove(player);
        int n = s.takeBack(player, l.team);
        if (n > 0) {
            Feed.post(l.team, Component.translatableWithFallback("rysclaims.feed.took", "%s took back own chunks: %s",
                Commands.playerName(ClaimsServer.server(), player), n), false);
        }
        return n > 0 ? Msg.t("take.done", "Taken back: %s chunks", n) : Msg.t("take.no_room", "No room in your personal limit");
    }

    public static void onAnswer(ServerPlayer player, ClaimsNet.Answer a) {
        if (!ClaimsServer.running()) return;
        if (a.kind() == PlotDeals.GIVE || a.kind() == PlotDeals.LEND) {
            player.sendSystemMessage(PlotDeals.answer(player, a.yes()));
            return;
        }
        if (a.kind() != JOIN && a.kind() != LEAVE) return;
        player.sendSystemMessage(answer(player.getUUID(), a.kind(), a.yes()));
    }

    /** Строка предпросмотра слияния у лидеров (план, раздел 8): «Земля: 61 чанк перейдёт команде, лимита хватает». */
    static List<TeamsApi.MergeLine> preview(UUID from, UUID into) {
        if (!ClaimsServer.running()) return List.of();
        int[] p = ClaimsServer.service().mergePreview(from, into);
        if (p[0] == 0) return List.of();
        Component text = p[1] == 0
            ? Component.translatableWithFallback("rysclaims.merge.fits", "Land: %s chunks will go to the team, the limit is enough", p[0])
            : Component.translatableWithFallback("rysclaims.merge.over", "Land: %s chunks will go to the team, %s over the limit: the extra land stays 7 days, no new claims", p[0], p[1]);
        return List.of(new TeamsApi.MergeLine(Feed.SOURCE, text, p[1] > 0));
    }

    static void clear() {
        LEFT.clear();
    }
}
