package works.repka.rysclaims.compat;

import java.util.Collection;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.util.FakePlayer;
import org.jetbrains.annotations.Nullable;
import works.repka.rysclaims.compat.sable.SableLand;
import works.repka.rysclaims.data.Rights;
import works.repka.rysclaims.server.Protection;

/**
 * Предмет в руках игрока, который меняет блоки по площади или вдали без событий и {@code mayInteract} (скептик 25.12, П2):
 * жезлы и рожки Botania, скипетры Cyclic, заполнитель Actually Additions, косилка Just Dire Things, кирка Draconic.
 * Правый клик по чужому блоку закрыт событием и так, здесь закрыта работа через границу. Право: «Строить» самого игрока.
 */
public final class Hands {
    /** Последний ответ: предмет перебирает тысячи блоков подряд, а право у чанка одно. Только поток сервера. */
    private static @Nullable Player lastPlayer;
    private static @Nullable Level lastLevel;
    private static long lastChunk, lastTime;
    private static boolean lastMay;

    private Hands() {}

    /** Может ли {@code who} менять блок. Не игрок и сторона клиента: да. Отказ виден игроку и попадает в журнал земли. */
    public static boolean may(@Nullable Entity who, Level level, BlockPos pos) {
        if (!(who instanceof Player player) || !(level instanceof ServerLevel server) || !server.getServer().isSameThread()) return true;
        // фейковый игрок судится по тикающей машине, блок постройки Sable по её дому: ответ чанка тут не годится
        if (player instanceof FakePlayer || SableLand.toWorld(level, pos) != pos) return Protection.check(player, level, pos, Rights.Action.BUILD);
        long chunk = ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4);
        long time = level.getGameTime();
        if (player == lastPlayer && level == lastLevel && chunk == lastChunk && time == lastTime) return lastMay;
        boolean may = Protection.check(player, level, pos, Rights.Action.BUILD);
        lastPlayer = player;
        lastLevel = level;
        lastChunk = chunk;
        lastTime = time;
        lastMay = may;
        return may;
    }

    /** Складывает в {@code out} только те блоки, которые игроку можно менять. */
    public static <C extends Collection<BlockPos>> C keep(@Nullable Entity who, Level level, Collection<BlockPos> cells, C out) {
        for (BlockPos p : cells) if (may(who, level, p)) out.add(p);
        return out;
    }

    /** Можно ли менять блоки во всех чанках квадрата с радиусом {@code r} (предмет сам выбирает блок и не говорит какой). */
    public static boolean mayAround(@Nullable Entity who, Level level, BlockPos center, int r) {
        for (int x = (center.getX() - r) >> 4; x <= (center.getX() + r) >> 4; x++) {
            for (int z = (center.getZ() - r) >> 4; z <= (center.getZ() + r) >> 4; z++) {
                if (!may(who, level, new BlockPos(x << 4, center.getY(), z << 4))) return false;
            }
        }
        return true;
    }
}
