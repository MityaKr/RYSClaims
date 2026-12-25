package works.repka.rysclaims.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import works.repka.rysclaims.compat.Hands;

/**
 * Предметы Actually Additions 1.3.26 (скептик 25.12, П2): жезл заполнения ставит {@code setBlock} между двумя точками,
 * сдуватель листвы ломает {@code destroyBlock} в 5 блоках, оба без событий. Жезл видит чужой блок бедроком и пропускает
 * его без траты предмета; сдуватель сам выбирает блок, поэтому рядом с чужой землёй не работает.
 */
@Pseudo
@Mixin(targets = {
    "de.ellpeck.actuallyadditions.mod.items.Filler",
    "de.ellpeck.actuallyadditions.mod.items.ItemLeafBlower"
}, remap = false)
abstract class ActuallyHandsMixin {
    @WrapOperation(method = "inventoryTick", require = 0, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState rysclaims$fill(Level level, BlockPos pos, Operation<BlockState> original, @Local(argsOnly = true) Entity holder) {
        return Hands.may(holder, level, pos) ? original.call(level, pos) : Blocks.BEDROCK.defaultBlockState();
    }

    @Inject(method = "onUseTick", at = @At("HEAD"), cancellable = true, require = 0)
    private void rysclaims$blow(Level level, LivingEntity user, ItemStack stack, int left, CallbackInfo ci) {
        if (!Hands.mayAround(user, level, user.blockPosition(), 5)) ci.cancel();
    }
}
