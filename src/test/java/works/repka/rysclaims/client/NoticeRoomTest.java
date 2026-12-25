package works.repka.rysclaims.client;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Уведомление над окном земли стоит под рядом страниц и не закрывает кнопки у нижнего края. */
class NoticeRoomTest {
    /** Обычное окно и сжатое на экране 480×270. */
    private static final int[][] WINDOWS = {{20, 18, LandView.W, LandView.H}, {8, 8, 464, 254}};

    @Test
    void pagesAndButtonsStayVisible() {
        for (int[] w : WINDOWS) {
            for (LandView.Page p : LandView.Page.values()) {
                int[] a = NoticeRoom.of(p, w[0], w[1], w[2], w[3]);
                assertTrue(a[1] >= w[1] + LandView.HEADER + LandView.BAR, p + ": ряд страниц");
                // полоса «Вернуть» внизу занимает 30, кнопка «Занять на карте» 24
                assertTrue(a[1] + a[3] <= w[1] + w[3] - 30, p + ": низ");
                assertTrue(a[0] >= w[0] && a[0] + a[2] <= w[0] + w[2], p + ": в окне");
                assertTrue(a[2] >= 160 && a[3] >= 58, p + ": целая карточка");
            }
        }
    }

    @Test
    void rowButtonsStayFree() {
        int[] plots = NoticeRoom.of(LandView.Page.PLOTS, 0, 0, 600, 364), log = NoticeRoom.of(LandView.Page.LOG, 0, 0, 600, 364);
        assertTrue(plots[0] + plots[2] <= 600 - 12 - NoticeRoom.ROW_BUTTONS);
        // список журнала кончается за 12 до правой колонки
        assertTrue(log[0] >= 600 - 12 - 170);
    }
}
