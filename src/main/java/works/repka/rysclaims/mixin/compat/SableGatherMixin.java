package works.repka.rysclaims.mixin.compat;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.Collection;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import works.repka.rysclaims.compat.sable.SableAssembly;

/**
 * {@code SimAssemblyHelper.assembleFromSingleBlock(уровень, сам, откуда, …)} Simulated 1.3.2 (CFR): общий путь сборщика и
 * поворотного подшипника. Якорь для Sable он берёт первым из хэш-набора блоков, поэтому судить по якорю нельзя: дом и
 * чужие блоки считаем здесь, пока известно место самого сборщика.
 */
@Pseudo
@Mixin(targets = "dev.simulated_team.simulated.util.SimAssemblyHelper", remap = false)
abstract class SableGatherMixin {
    @ModifyExpressionValue(method = "assembleFromSingleBlock", require = 0, at = @At(value = "INVOKE",
        target = "Ldev/simulated_team/simulated/util/assembly/SimAssemblyContraption;getBlocks()Ljava/util/Collection;"))
    private static Collection<BlockPos> rysclaims$gathered(Collection<BlockPos> blocks, @Local(argsOnly = true) Level level,
                                                           @Local(argsOnly = true, ordinal = 0) BlockPos self) {
        return SableAssembly.gathered(level, self, blocks);
    }
}
