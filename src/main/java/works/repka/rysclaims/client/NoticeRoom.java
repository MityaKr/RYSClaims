package works.repka.rysclaims.client;

/**
 * Место уведомлений в окне земли на страницах без карты чанков: полоса внизу, под рядом страниц и выше кнопок у нижнего края.
 * По ширине там, где у страницы нет своих кнопок.
 */
final class NoticeRoom {
    /** Высота полосы: самая высокая карточка (кнопки, две строки имени и две текста) около 58. */
    static final int H = 62;
    /** Внизу страницы «Занять на карте», итог правки и полоса «Вернуть»: уведомление выше них. */
    static final int FOOT = 32;
    /** Кнопки строк («На карте», «Лимиты», меню) у правого края списка. */
    static final int ROW_BUTTONS = 130;
    /** Правая колонка журнала: под настройками пусто. */
    static final int LOG_SIDE = 170;
    /** Страница «Сервер»: под словами строк слева, их переключатели и «Перенести» правее. */
    static final int SERVER_SIDE = 176;
    private static final int PAD = 12;

    private NoticeRoom() {}

    /** {@code {x, y, w, h}} в единицах окна {@code (wx, wy, ww, wh)}. */
    static int[] of(LandView.Page page, int wx, int wy, int ww, int wh) {
        int x = wx + PAD, w = ww - PAD * 2, y = wy + wh - FOOT - H;
        return switch (page) {
            case PLOTS, TEAMS -> new int[] {x, y, w - ROW_BUTTONS, H};
            case LOG -> new int[] {x + w - LOG_SIDE, y, LOG_SIDE, H};
            case SERVER -> new int[] {x, y, SERVER_SIDE, H};
            default -> new int[] {x, y, w, H};
        };
    }
}
