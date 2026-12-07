package works.repka.rysclaims.client;

import works.repka.ryscore.map.MapApi;

/**
 * Перетаскивание карты в режиме «Приват»: блок, за который взялись, держится под курсором.
 *
 * <p>Середину полотна считать нельзя: {@link MapApi.Surface#width()} это видимая часть (без правой панели режима), а
 * {@link MapApi.Surface#center} ставит блок в середину полного полотна. Раньше середина бралась по видимой ширине, и каждое
 * движение мыши уносило карту ещё на половину панели. Поэтому сдвиг меряется по самому полотну: куда попал курсор после
 * пробной установки, на столько и поправляем.
 */
final class MapGrab {
    private double blockX, blockZ;

    /** Взялись за карту в точке окна. */
    void grab(MapApi.Surface s, double x, double y) {
        blockX = s.blockX(x);
        blockZ = s.blockZ(y);
    }

    /** Курсор сдвинулся: взятый блок снова под ним. */
    void drag(MapApi.Surface s, double x, double y) {
        s.center(blockX, blockZ);
        s.center(2 * blockX - s.blockX(x), 2 * blockZ - s.blockZ(y));
    }
}
