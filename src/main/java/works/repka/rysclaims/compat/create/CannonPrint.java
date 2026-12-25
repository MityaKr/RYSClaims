package works.repka.rysclaims.compat.create;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import org.jetbrains.annotations.Nullable;
import works.repka.rysclaims.server.Machines;

/**
 * Пушка схем (Create 6.0.10, такая же у Applied Create 1.1.7): до 256 блоков в сторону, ставит и стирает блоки и ставит
 * сущности без игрока и событий. Судится как машина по месту пушки ({@link Machines}), в два прохода:
 *
 * <ol>
 * <li>до выстрела ({@link #mayPlace} в {@code shouldPlace}, {@link #print} в {@code SchematicPrinter.shouldPlaceCurrent}):
 * закрытая цель пропускается, как занятая, предмет и порох не тратятся, печать идёт дальше. В список материалов закрытые
 * блоки тоже не попадают;</li>
 * <li>при попадании ({@link #mayLand} в {@code LaunchedItem.update}): снаряд, который уже летел (из сохранения, или землю
 * заняли за время полёта), пропадает. Предмет не возвращается: снаряд хранит только значок, а не всё потраченное.</li>
 * </ol>
 *
 * <p>Пояс Create один выстрел тянет целиком, кровать ставит вторую половину сама: судятся все их клетки.
 */
public final class CannonPrint {
    /** Дальше стольких звеньев {@code BeltConnectorItem.createBelts} пояс не тянет. */
    private static final int MAX_BELT = 1002;

    /** Закрытая клетка последней цели, которую {@link #mayPlace} не пустил, и сама цель. Только поток сервера. */
    private static @Nullable BlockPos refused, refusedFor;

    private CannonPrint() {}

    /** Пушка поставила бы блок схемы {@code state} в {@code pos}: открыты ли ей все его клетки. Без журнала: так же собирается список материалов. */
    public static boolean mayPlace(Object cannon, BlockPos pos, BlockState state, @Nullable BlockEntity schematic) {
        if (!(cannon instanceof BlockEntity be) || be.getLevel() == null || be.getLevel().isClientSide) return true;
        refused = Machines.closed(be, be.getLevel(), cells(pos, state, belt(schematic, BELT_LENGTH)));
        refusedFor = refused == null ? null : pos;
        return refused == null;
    }

    /**
     * Очередная цель печати {@code target} (блок или сущность). {@code would}: пушка собиралась стрелять. Отказ пишется в
     * журнал хозяев, тем, кто стоит у пушки, показывается причина. Печатает не блок-сущность (мгновенная печать в творческом): решение не меняется.
     */
    public static boolean print(@Nullable BlockPos target, Level level, boolean would) {
        BlockEntity cannon = cannon(level);
        if (cannon == null || target == null || level.isClientSide) return would;
        BlockPos closed = would ? target : target.equals(refusedFor) ? refused : null;
        refused = refusedFor = null;
        if (closed == null || Machines.blockEntity(cannon, level, closed)) return would;
        if (cannon instanceof PrintingCannon c) c.rysclaims$skip();
        Machines.tellSkipped(level, cannon.getBlockPos(), closed);
        return false;
    }

    /** Снаряд {@code item} ({@code LaunchedItem}) долетел: можно ли ему ставить. */
    public static boolean mayLand(Object item, Level level) {
        if (!(value(item, TARGET) instanceof BlockPos target)) return true;
        int belt = belt(item, LENGTH);
        // пояс из одного звена Create тянет на тысячу блоков (начало и конец совпали): длина приходит из файла схемы
        if (belt == 1 && Machines.guarded(level)) return false;
        List<BlockPos> cells = value(item, STATE) instanceof BlockState state ? cells(target, state, belt) : List.of(target);
        if (value(item, ENTITY) instanceof Entity e && !e.blockPosition().equals(target)) cells = List.of(target, e.blockPosition());
        BlockEntity cannon = cannon(level);
        for (BlockPos cell : cells) {
            boolean ok = cannon != null ? Machines.blockEntity(cannon, level, cell)
                : Machines.at(level, null, null, cell, "create:schematicannon", Machines.FAR);
            if (!ok) return false;
        }
        return true;
    }

    /** Пушка в своём тике. Ускорители времени зовут тик мимо обёртки чанка, поэтому первой идёт отметка самой пушки. */
    private static @Nullable BlockEntity cannon(Level level) {
        BlockEntity be = Machines.actor();
        if (be == null || be.getLevel() != level) be = Machines.ticking();
        return be != null && be.getLevel() == level ? be : null;
    }

    /** Все клетки, которые займёт блок схемы; {@code belt} длина пояса или -1. */
    private static List<BlockPos> cells(BlockPos pos, BlockState state, int belt) {
        if (!state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return List.of(pos);
        Direction facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        if (state.hasProperty(BlockStateProperties.BED_PART)) return List.of(pos, pos.relative(facing));
        if (belt < 0) return List.of(pos);
        String slope = property(state, "slope"), part = property(state, "part");
        return slope == null || part == null ? List.of(pos) : beltCells(pos, facing, slope, part.equals("start"), belt);
    }

    /** Клетки пояса от его конца {@code pos}, как их считают {@code LaunchedItem.ForBelt.place} и {@code BeltBlock.nextSegmentPosition}. */
    public static List<BlockPos> beltCells(BlockPos pos, Direction facing, String slope, boolean start, int length) {
        int side = start ? 1 : -1;
        int up = switch (slope) {
            case "vertical" -> facing.getAxisDirection().getStep() * side;
            case "upward" -> side;
            case "downward" -> -side;
            default -> 0;
        };
        int along = slope.equals("vertical") ? 0 : side;
        // длина 0 (схема без данных пояса): Create тянет пояс на одно звено назад
        int from = length == 0 ? -1 : 0, to = Math.max(1, Math.min(length, MAX_BELT));
        List<BlockPos> out = new ArrayList<>(to - from);
        for (int i = from; i < to; i++) out.add(pos.offset(facing.getStepX() * along * i, up * i, facing.getStepZ() * along * i));
        return out;
    }

    private static @Nullable String property(BlockState state, String name) {
        Property<?> p = state.getBlock().getStateDefinition().getProperty(name);
        return p == null ? null : valueName(state, p);
    }

    private static <T extends Comparable<T>> String valueName(BlockState state, Property<T> p) {
        return p.getName(state.getValue(p));
    }

    // ---- поля Create отражением: другая версия без поля значит «не знаем», судится одна клетка ----

    private static int belt(@Nullable Object owner, Reader length) {
        return owner != null && value(owner, length) instanceof Integer n ? n : -1;
    }

    private static @Nullable Object value(Object owner, Reader reader) {
        Field f = reader.get(owner.getClass()).field;
        try {
            return f == null ? null : f.get(owner);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    private static final Reader TARGET = new Reader("target"), STATE = new Reader("state"), LENGTH = new Reader("length"),
        ENTITY = new Reader("entity"), BELT_LENGTH = new Reader("beltLength");

    private record Found(@Nullable Field field) {}

    /** Открытое поле класса по имени, найденное один раз. */
    private static final class Reader extends ClassValue<Found> {
        private final String name;

        Reader(String name) {
            this.name = name;
        }

        @Override
        protected Found computeValue(Class<?> type) {
            try {
                return new Found(type.getField(name));
            } catch (NoSuchFieldException | LinkageError e) {
                return new Found(null);
            }
        }
    }
}
