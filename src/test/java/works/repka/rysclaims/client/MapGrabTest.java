package works.repka.rysclaims.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import works.repka.ryscore.map.MapApi;

/** Перетаскивание карты средней кнопкой в режиме «Приват»: взятый блок держится под курсором при любом масштабе. */
class MapGrabTest {
    /** Полотно как у окна карты: центр в середине полной ширины, а width() это видимая часть без правой панели. */
    private static final class Canvas implements MapApi.Surface {
        final int x, y, full, height, panel;
        double centerX, centerZ, zoom;

        Canvas(int x, int y, int full, int height, int panel, double zoom) {
            this.x = x;
            this.y = y;
            this.full = full;
            this.height = height;
            this.panel = panel;
            this.zoom = zoom;
        }

        @Override public ResourceKey<Level> dimension() { return null; }
        @Override public int x() { return x; }
        @Override public int y() { return y; }
        @Override public int width() { return full - panel; }
        @Override public int height() { return height; }
        @Override public double pixelsPerBlock() { return zoom; }
        @Override public double screenX(double blockX) { return x + full / 2.0 + (blockX - centerX) * zoom; }
        @Override public double screenY(double blockZ) { return y + height / 2.0 + (blockZ - centerZ) * zoom; }
        @Override public double blockX(double screenX) { return centerX + (screenX - x - full / 2.0) / zoom; }
        @Override public double blockZ(double screenY) { return centerZ + (screenY - y - height / 2.0) / zoom; }

        @Override
        public void center(double blockX, double blockZ) {
            centerX = blockX;
            centerZ = blockZ;
        }

        @Override
        public void zoom(double pixelsPerBlock) {
            zoom = pixelsPerBlock;
        }
    }

    private static final int[][] WINDOWS = {{0, 20, 480, 250}, {130, 34, 500, 330}, {97, 41, 1143, 701}};
    private static final int[] PANELS = {0, 180};
    private static final double[] ZOOMS = {0.75, 1, 1.6, 4, 16};

    /** Сотня мелких движений: карта сдвигается ровно на путь мыши, а не на полпанели за каждое движение. */
    @Test
    void mapMovesExactlyAsTheMouse() {
        for (int[] w : WINDOWS) for (int panel : PANELS) for (double zoom : ZOOMS) {
            Canvas c = new Canvas(w[0], w[1], w[2], w[3], panel, zoom);
            c.center(5824.5, -26097.25);
            MapGrab g = new MapGrab();
            double mx = w[0] + 40.5, my = w[1] + 33.25;
            g.grab(c, mx, my);
            for (int i = 0; i < 100; i++) g.drag(c, mx += 0.5, my -= 0.25);
            String what = w[2] + "x" + w[3] + " панель " + panel + " масштаб " + zoom;
            assertEquals(5824.5 - 50 / zoom, c.centerX, 1e-6, what);
            assertEquals(-26097.25 + 25 / zoom, c.centerZ, 1e-6, what);
        }
    }

    /** Мышь стоит: карта стоит. */
    @Test
    void stillMouseKeepsTheMap() {
        Canvas c = new Canvas(130, 34, 500, 330, 180, 0.75);
        c.center(100, 200);
        MapGrab g = new MapGrab();
        g.grab(c, 300, 200);
        for (int i = 0; i < 50; i++) g.drag(c, 300, 200);
        assertEquals(100, c.centerX, 1e-9);
        assertEquals(200, c.centerZ, 1e-9);
    }

    /** Колесо во время перетаскивания: взятый блок остаётся под курсором. */
    @Test
    void zoomWhileDragging() {
        Canvas c = new Canvas(130, 34, 500, 330, 180, 1);
        c.center(-40, 70);
        MapGrab g = new MapGrab();
        g.grab(c, 250, 150);
        double bx = c.blockX(250), bz = c.blockZ(150);
        g.drag(c, 260, 160);
        c.zoom(4);
        g.drag(c, 270, 140);
        assertEquals(bx, c.blockX(270), 1e-9);
        assertEquals(bz, c.blockZ(140), 1e-9);
    }
}
