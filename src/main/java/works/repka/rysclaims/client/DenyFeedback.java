package works.repka.rysclaims.client;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import works.repka.ryscore.theme.ThemeManager;
import works.repka.ryscore.ui.Draw;
import works.repka.ryscore.ui.Icons;
import works.repka.ryscore.ui.Notice;
import works.repka.ryscore.ui.Notices;

/**
 * Что видит игрок при отказе (план, раздел 11, «Что видит игрок при отказе», макет {@code 06}): у прицела на секунду замок
 * и короткая причина; тост один раз за заход на чужую землю, при первой попытке, без звука. Причину шлёт сервер пакетом
 * {@code Denied} или гашение нажатия на клиенте ({@link InputGate}) до пакета.
 */
public final class DenyFeedback {
    /** Сколько держится замок у прицела и сколько он гаснет. */
    private static final long SHOW_MS = 1000, FADE_MS = 250;
    /** Тост той же земли не чаще раза в 5 минут: «один раз за вход» без знания границ на клиенте. */
    private static final long TOAST_MS = 5 * 60_000;
    private static final int FALLBACK_DENY = 0xFFE0564B;

    private static @Nullable Component text;
    private static long shownAt;
    private static final Map<String, Long> TOASTED = new HashMap<>();

    private DenyFeedback() {}

    public static void show(String reason, String owner) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        text = text(reason);
        shownAt = System.currentTimeMillis();
        toast(reason, owner);
    }

    /**
     * Хозяевам (макет {@code 06b}): «На земле команды чужой: Grib_ok» и что он пытался, где. Сервер шлёт не чаще раза в 5
     * минут на одного чужого и только если команда включила тост в журнале.
     */
    public static void ownerAlert(String name, String reason, String plot) {
        String what = Component.translatableWithFallback("rysclaims.alert.reason." + reason, reason).getString();
        String note = plot.isEmpty() ? what : Component.translatableWithFallback("rysclaims.alert.at", "%s · %s", what,
            plot.startsWith("#") ? Words.t("plot.unnamed", plot.substring(1)) : plot).getString();
        Notices.show(Notice.card(Notice.CLAIMS, "owner_alert").icon(Icons.Shape.SHIELD)
            .title(Component.translatableWithFallback("rysclaims.alert.title", "Stranger on team land: %s", name).getString()).note(note).important(true));
    }

    /**
     * Вопрос сервера кнопками (план, раздел 8): при вступлении «Отдать личную землю команде?» (макет 45), при уходе «Забрать
     * свои чанки?». Ответ уходит пакетом {@code Answer}; без ответа земля остаётся личной, вопрос повторится при входе через сутки.
     */
    public static void question(works.repka.rysclaims.net.ClaimsNet.Question q) {
        if (q.kind() == 2 || q.kind() == 3) {
            plotQuestion(q);
            return;
        }
        boolean join = q.kind() == 0;
        String title = join ? Words.t("question.join.title", Words.chunks(q.count())) : Words.t("question.leave.title", Words.chunks(q.count()));
        String note = join ? Words.t(q.fits() ? "question.join.note" : "question.join.no_room", q.team()) : Words.t("question.leave.note", q.team());
        Notice n = Notice.buttons(Notice.CLAIMS, join ? "question_join" : "question_leave").icon(Icons.Shape.SHIELD).title(title).note(note)
            .millis(join ? 60_000 : 120_000);
        if (join) {
            n.button(Words.t("question.join.keep"), false, () -> LandCache.send(new works.repka.rysclaims.net.ClaimsNet.Answer(0, false)), Words.t("question.join.keep.hint"));
            if (q.fits()) n.button(Words.t("question.join.give"), true, () -> LandCache.send(new works.repka.rysclaims.net.ClaimsNet.Answer(0, true)), Words.t("question.join.give.hint"));
        } else {
            n.button(Words.t("question.leave.no"), false, () -> {}, Words.t("question.leave.no.hint"));
            n.button(Words.t("question.leave.take"), true, () -> LandCache.send(new works.repka.rysclaims.net.ClaimsNet.Answer(1, true)), Words.t("question.leave.take.hint"));
        }
        Notices.show(n);
    }

    /** Предложение участка (передача или аренда): «Принять» и «Отказаться», без места у команды только «Отказаться». */
    private static void plotQuestion(works.repka.rysclaims.net.ClaimsNet.Question q) {
        boolean lend = q.kind() == 3;
        String title = lend ? Words.t("question.lend.title", q.team(), q.days()) : Words.t("question.give.title", q.team());
        String note = Words.t(q.fits() ? "question.plot.note" : "question.plot.no_room", q.plot(), Words.chunks(q.count()));
        Notice n = Notice.buttons(Notice.CLAIMS, "question_plot").icon(Icons.Shape.SHIELD).title(title).note(note).millis(120_000);
        n.button(Words.t("question.plot.no"), false, () -> LandCache.send(new works.repka.rysclaims.net.ClaimsNet.Answer(q.kind(), false)), Words.t(lend ? "question.lend.no.hint" : "question.give.no.hint"));
        if (q.fits()) n.button(Words.t("question.plot.yes"), true, () -> LandCache.send(new works.repka.rysclaims.net.ClaimsNet.Answer(q.kind(), true)), Words.t(lend ? "question.lend.yes.hint" : "question.give.yes.hint", q.days()));
        Notices.show(n);
    }

    public static Component text(String reason) {
        return Component.translatableWithFallback("rysclaims.deny." + reason, "You cannot do this here");
    }

    private static void toast(String reason, String owner) {
        if ("pvp".equals(reason) || "wilderness".equals(reason)) return;
        String key = owner.isEmpty() ? "?" : owner;
        long now = System.currentTimeMillis();
        Long last = TOASTED.get(key);
        if (last != null && now - last < TOAST_MS) return;
        TOASTED.put(key, now);
        String title = owner.isEmpty()
            ? Component.translatableWithFallback("rysclaims.toast.hidden", "This land is taken").getString()
            : LandCache.isServerLand(owner) ? LandLayer.serverLand(owner).getString()
            : Component.translatableWithFallback("rysclaims.toast.foreign", "Land of %s", owner).getString();
        Notices.show(Notice.card(Notice.CLAIMS, "deny").icon(Icons.Shape.SHIELD).title(title).note(text(reason).getString()).bad());
    }

    /** Слой над прицелом: замок и причина под ним, затухание в конце. Прячется с интерфейсом (F1). */
    public static void render(GuiGraphics g, DeltaTracker delta) {
        Component t = text;
        if (t == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.player == null) return;
        long age = System.currentTimeMillis() - shownAt;
        if (age > SHOW_MS + FADE_MS) {
            text = null;
            return;
        }
        float alpha = age <= SHOW_MS ? 1f : 1f - (age - SHOW_MS) / (float) FADE_MS;
        int a = Math.max(8, (int) (alpha * 255)) << 24;
        int deny = denyColor();
        int cx = g.guiWidth() / 2, cy = g.guiHeight() / 2;
        Font font = mc.font;
        Draw.lock(g, cx - 3, cy + 7, (deny & 0xFFFFFF) | a);
        int w = font.width(t);
        g.drawString(font, t, cx - w / 2, cy + 18, 0xFFFFFF | a, true);
    }

    private static int denyColor() {
        try {
            return ThemeManager.get().c("map.deny");
        } catch (RuntimeException e) {
            return FALLBACK_DENY;
        }
    }

    public static void reset() {
        text = null;
        TOASTED.clear();
    }
}
