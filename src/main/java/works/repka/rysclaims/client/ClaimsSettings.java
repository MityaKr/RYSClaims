package works.repka.rysclaims.client;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import works.repka.ryscore.settings.SettingsPage;
import works.repka.ryscore.settings.SettingsPage.Group;
import works.repka.ryscore.settings.SettingsPage.Section;
import works.repka.ryscore.settings.SettingsPages;
import works.repka.ryscore.settings.SettingsRow;
import works.repka.ryscore.ui.Icons;
import works.repka.rysclaims.RYSClaims;
import works.repka.rysclaims.net.ClaimsNet;

/**
 * Страница «Приват» в окне «Настройки RYS» (ядро 1.35): правила земли для всего сервера, видна оператору. Данные те же, что
 * были у страницы «Сервер» окна земли ({@link ClaimsNet.AdminState}), каждая правка уходит сразу.
 */
public final class ClaimsSettings {
    public static final ResourceLocation PAGE = ResourceLocation.fromNamespaceAndPath(RYSClaims.MODID, "server");
    private static final List<String> CROSS = List.of("false", "true"), PRESET = List.of("team", "team_and_allies", "open");
    private static final long UNDO_MS = 30_000;
    /** Правки, на которые сервер ещё не прислал новое состояние: показываем их сразу. */
    private static final Map<String, String> SENT = new HashMap<>();
    private static ClaimsNet.@Nullable AdminState sentTo;
    private static long sentAt;
    /** Значения до правок последних 30 секунд. */
    private static final Map<String, String> UNDO = new LinkedHashMap<>();
    private static long undoUntil;

    private ClaimsSettings() {}

    private static Component t(String key, Object... args) {
        return Component.translatable("rysclaims.admin." + key, args);
    }

    static boolean operator() {
        ClaimsNet.Hello h = LandCache.hello();
        return h != null && h.op();
    }

    /** Что открывает шестерёнка окна земли: оператору правила привата, остальным общий «Вид». */
    static ResourceLocation home() {
        return operator() ? PAGE : SettingsPages.LOOK;
    }

    private static String get(String key) {
        ClaimsNet.AdminState a = LandCache.admin();
        // ответа нет три секунды: сервер правку не принял, показываем то, что на сервере
        if (a != sentTo || System.currentTimeMillis() - sentAt > 3000) {
            SENT.clear();
            sentTo = a;
        }
        String sent = SENT.get(key);
        return sent != null ? sent : a == null ? "" : a.get(key);
    }

    private static void set(String key, String value) {
        long now = System.currentTimeMillis();
        if (now > undoUntil) UNDO.clear();
        UNDO.putIfAbsent(key, get(key));
        undoUntil = now + UNDO_MS;
        SENT.put(key, value);
        sentAt = System.currentTimeMillis();
        LandCache.send(new ClaimsNet.AdminEdit("setting", key, value));
    }

    private static void undo() {
        UNDO.forEach((k, v) -> {
            SENT.put(k, v);
            sentAt = System.currentTimeMillis();
            LandCache.send(new ClaimsNet.AdminEdit("setting", k, v));
        });
        UNDO.clear();
    }

    private static SettingsRow<Integer> number(String key, int max, int step, int def) {
        return SettingsRow.number(t("s." + key), key.equals("logDays") ? 1 : 0, max, step, () -> {
            try {
                return Integer.parseInt(get(key));
            } catch (NumberFormatException e) {
                return 0;
            }
        }, v -> set(key, Integer.toString(v))).def(def);
    }

    private static SettingsRow<Boolean> toggle(String key, boolean def) {
        return SettingsRow.toggle(t("s." + key), () -> Boolean.parseBoolean(get(key)), v -> set(key, Boolean.toString(v))).def(def);
    }

    private static SettingsRow<String> choice(String key, List<String> values, String def) {
        return SettingsRow.choice(t("s." + key), values, v -> t("v." + key + "." + v), () -> get(key).toLowerCase(Locale.ROOT), v -> set(key, v)).def(def);
    }

    static void register() {
        List<Section> rows = List.of(
            Section.of(t("card.limits"),
                number("claimsPerTeam", 1_000_000, 50, 500).note(t("s.claimsPerTeam.note")), number("claimsPerMember", 100_000, 10, 0).note(t("s.perMember.note")),
                number("forcePerTeam", 1_000_000, 5, 25).note(t("s.forcePerTeam.note")), number("forcePerMember", 100_000, 1, 0).note(t("s.perMember.note")),
                choice("maxForceLoadMode", List.of("online", "always"), "online"), toggle("adjacentOnly", false)),
            Section.of(t("card.new_teams"),
                choice("build", PRESET, "team"), choice("open", PRESET, "team_and_allies"), choice("use", PRESET, "team_and_allies"), choice("entity", PRESET, "team"),
                toggle("teamsEditRights", true).note(t("s.teamsEditRights.note")), choice("allyMode", List.of("team", "all", "none"), "team")),
            Section.of(t("card.world"),
                choice("ownerlessExplosions", List.of("own", "never", "always"), "own").note(t("s.ownerlessExplosions.note")), choice("pistonsAcrossBorders", CROSS, "false"),
                choice("fluidsAcrossBorders", CROSS, "true"), choice("fireAcrossBorders", CROSS, "false"), choice("hoppersAcrossBorders", CROSS, "false")),
            Section.of(t("card.players"),
                choice("pvpMode", List.of("always", "team", "never"), "always"), toggle("noWilderness", false).note(t("s.noWilderness.note")), number("logDays", 365, 1, 7)),
            Section.of(t("card.rare"),
                number("bufferChunks", 16, 1, 0).note(t("s.bufferChunks.note")), number("idleDaysBeforeUnforce", 3650, 7, 0).note(t("s.idle.note")),
                number("idleDaysBeforeUnclaim", 3650, 7, 0).note(t("s.idleUnclaim.note")), toggle("plotDeals", true)),
            Section.of(t("card.import"),
                SettingsRow.action(t("import.row"), t("import.run"), s -> LandCache.send(new ClaimsNet.AdminEdit("import", "", ""))).note(t("import.empty"))
                    .visible(() -> can() && LandCache.admin().total() == 0),
                SettingsRow.action(t("import.row"), t("import.undo"), s -> LandCache.send(new ClaimsNet.AdminEdit("undo", "", "")))
                    .note(() -> t("import.has", LandCache.admin() == null ? 0 : LandCache.admin().total())).confirm(t("import.undo.sure")).visible(() -> can() && LandCache.admin().total() > 0),
                SettingsRow.info(t("import.row"), () -> "").note(t("import.level")).visible(() -> !can())),
            Section.of(null,
                SettingsRow.action(t("changed_row"), t("undo"), s -> undo()).shown(() -> Component.translatable("ryscore.settings.time.second",
                    Math.max(0, (undoUntil - System.currentTimeMillis() + 999) / 1000)).getString()).visible(() -> !UNDO.isEmpty() && System.currentTimeMillis() < undoUntil)));
        List<Section> waiting = List.of(Section.of(null, SettingsRow.info(Component.translatable("rysclaims.screen.waiting"), () -> "")));
        SettingsPage.builder(PAGE).group(Group.SERVER).order(50).title(t("page")).subtitle(t("page.sub")).icon(Icons.Shape.SHIELD).visible(ClaimsSettings::operator)
            .sections(() -> {
                LandCache.wantAdmin(4000);
                return LandCache.admin() == null ? waiting : rows;
            }).register();
    }

    private static boolean can() {
        return LandCache.admin() != null && LandCache.admin().canImport();
    }
}
