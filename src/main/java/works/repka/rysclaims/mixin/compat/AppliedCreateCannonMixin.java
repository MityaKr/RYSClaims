package works.repka.rysclaims.mixin.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import works.repka.rysclaims.compat.create.CannonPrint;
import works.repka.rysclaims.compat.create.PrintingCannon;
import works.repka.rysclaims.server.Machines;

/**
 * Пушка чертежей Applied Create 1.1.7 (скептик 25.12): своя копия пушки схем Create с тем же {@code SchematicPrinter} и теми
 * же снарядами {@code LaunchedItem}, но не её наследник: перехваты те же, что в {@code CreateSchematicannonMixin}.
 */
@Pseudo
@Mixin(targets = "com.loliball.appliedcreate.cannon.MEBlueprintCannonBlockEntity", remap = false)
abstract class AppliedCreateCannonMixin implements PrintingCannon {
    @Shadow private ItemStack missingItem;
    @Shadow private boolean positionNotLoaded;

    /** См. {@code CreateSchematicannonMixin}. */
    @Override
    public void rysclaims$skip() {
        if (missingItem == null) return;
        missingItem = null;
        positionNotLoaded = true;
    }

    @Inject(method = "tick", at = @At("HEAD"), require = 0)
    private void rysclaims$start(CallbackInfo ci) {
        Machines.actor(this);
    }

    @Inject(method = "tick", at = @At("RETURN"), require = 0)
    private void rysclaims$end(CallbackInfo ci) {
        Machines.actor(null);
    }

    @Inject(method = "shouldPlace", at = @At("RETURN"), cancellable = true, require = 0)
    private void rysclaims$place(BlockPos pos, BlockState state, BlockEntity be, BlockState toReplace, BlockState toReplaceOther,
                                 boolean isNormalCube, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && !CannonPrint.mayPlace(this, pos, state, be)) cir.setReturnValue(false);
    }
}
