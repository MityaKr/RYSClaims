package works.repka.rysclaims.mixin.compat;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import works.repka.rysclaims.compat.Hands;

/**
 * Способности инструментов Just Dire Things 1.5.7 (скептик 25.12, П2): косилка ломает траву и цветы в 5 блоках, врата
 * затмения прячут стену вглубь от клика, обе без событий. Остальное копание мода шлёт {@code BreakEvent}.
 */
@Pseudo
@Mixin(targets = "com.direwolf20.justdirethings.common.items.interfaces.AbilityMethods", remap = false)
abstract class JustDireHandsMixin {
    @ModifyExpressionValue(method = "lawnmower", require = 0, at = @At(value = "INVOKE",
        target = "Lcom/direwolf20/justdirethings/common/items/interfaces/Helpers;findTaggedBlocks(Lnet/minecraft/world/level/Level;Ljava/util/List;Lnet/minecraft/core/BlockPos;II)Ljava/util/Set;"))
    private static Set<BlockPos> rysclaims$mow(Set<BlockPos> cells, @Local(argsOnly = true) Level level, @Local(argsOnly = true) Player player) {
        return Hands.keep(player, level, cells, new HashSet<BlockPos>());
    }

    @ModifyReturnValue(method = "getEclipseGateBlocks", at = @At("RETURN"), require = 0)
    private static Set<BlockPos> rysclaims$gate(Set<BlockPos> cells, @Local(argsOnly = true) UseOnContext ctx) {
        return Hands.keep(ctx.getPlayer(), ctx.getLevel(), cells, new HashSet<BlockPos>());
    }
}
