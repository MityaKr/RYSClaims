package works.repka.rysclaims;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import works.repka.rysclaims.compat.create.CannonPrint;
import works.repka.rysclaims.data.Chunks;
import works.repka.rysclaims.data.ClaimData;
import works.repka.rysclaims.data.Rights;
import works.repka.rysclaims.data.Settings;
import works.repka.rysclaims.data.TeamLand;
import works.repka.rysclaims.server.ClaimService;
import works.repka.rysclaims.server.Machines;

/**
 * Правила З5 для Create без игры: постройка судится по месту якоря (блока управления), хозяина у неё нет; рука и
 * воронка по месту своей блок-сущности; машина с профилем хозяина (установщик) по его правам.
 */
class CreateRulesTest {
    static final String OW = "minecraft:overworld";
    static final UUID TEAM = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-0000000000bb");
    static final UUID LEADER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID STRANGER = UUID.fromString("00000000-0000-0000-0000-000000000004");

    Settings settings;
    ClaimService service;
    final long own = Chunks.pack(0, 0), own2 = Chunks.pack(1, 0), foreign = Chunks.pack(2, 0), wild = Chunks.pack(5, 5);

    @BeforeEach
    void setUp() {
        settings = new Settings();
        FakeTeams teams = new FakeTeams().team(TEAM, LEADER).team(OTHER, STRANGER);
        service = new ClaimService(new ClaimData(settings.defaultRights), () -> settings, teams, () -> 0L, new ClaimService.Hooks() {});
        service.claim(null, TEAM, OW, LongArrayList.of(own, own2), true);
        service.claim(null, OTHER, OW, LongArrayList.of(foreign), true);
    }

    private boolean contraption(long anchor, long target) {
        return service.canMachine(OW, anchor, null, target, Rights.Action.BUILD, Machines.FAR);
    }

    @Test
    void contraptionWorksOnItsLandAndWild() {
        assertTrue(contraption(own, own2), "бур постройки на своей земле копает");
        assertTrue(contraption(own, wild), "на свободной земле копает");
        assertTrue(contraption(wild, wild), "постройка со свободной земли на свободной");
    }

    /** Клетки пояса от обоих концов: пушка схем ставит пояс целиком, а конец может лежать за границей. */
    @Test
    void beltCells() {
        BlockPos p = new BlockPos(10, 64, 10);
        assertEquals(List.of(p, p.east(), p.east(2)), CannonPrint.beltCells(p, Direction.EAST, "horizontal", true, 3));
        assertEquals(List.of(p, p.west()), CannonPrint.beltCells(p, Direction.EAST, "horizontal", false, 2));
        assertEquals(List.of(p, p.offset(0, 1, 1)), CannonPrint.beltCells(p, Direction.SOUTH, "upward", true, 2));
        assertEquals(List.of(p, p.offset(0, -1, -1)), CannonPrint.beltCells(p, Direction.SOUTH, "upward", false, 2));
        assertEquals(List.of(p, p.offset(0, -1, 1)), CannonPrint.beltCells(p, Direction.SOUTH, "downward", true, 2));
        assertEquals(List.of(p, p.above()), CannonPrint.beltCells(p, Direction.SOUTH, "vertical", true, 2));
        assertEquals(List.of(p, p.below()), CannonPrint.beltCells(p, Direction.NORTH, "vertical", true, 2));
        assertTrue(CannonPrint.beltCells(p, Direction.EAST, "horizontal", true, 0).contains(p.west()), "без длины Create тянет на звено назад");
    }

    @Test
    void contraptionStopsAtOtherTeam() {
        assertFalse(contraption(own2, foreign), "бур через границу не копает, сборка не берёт чужой блок, разборка не ставит");
        // поршень в own2, конец штока (anchor постройки) уже в чужом чанке: судит блок управления, а не anchor
        assertFalse(contraption(own2, foreign));
        // постройка, собранная на свободной земле: на земле команды как машина снаружи
        assertFalse(contraption(wild, own));
        service.data().landOrCreate(TEAM).flag(TeamLand.Flag.MACHINES_OUTSIDE, true);
        assertTrue(contraption(wild, own), "«Машины снаружи» хозяин земли включил сам");
    }

    @Test
    void ownerProfileDecidesForDeployer() {
        // установщик: фейковый игрок с UUID хозяина, место неизвестно
        assertTrue(service.canMachine(OW, Long.MIN_VALUE, LEADER, own, Rights.Action.BUILD));
        assertFalse(service.canMachine(OW, Long.MIN_VALUE, LEADER, foreign, Rights.Action.BUILD));
        assertTrue(service.canMachine(OW, Long.MIN_VALUE, STRANGER, foreign, Rights.Action.BUILD));
    }

    @Test
    void armOnlyOwnSideOfBorder() {
        assertTrue(contraption(own, own2), "рука у своей границы берёт из своего сундука");
        assertFalse(contraption(own2, foreign), "из сундука соседа за границей нет");
    }
}
