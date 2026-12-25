package works.repka.rysclaims.mixin.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import works.repka.rysclaims.compat.create.CannonPrint;

/**
 * Печать схемы Create 6.0.10: про сущности схемы (рамки, стойки) {@code shouldPlaceCurrent} отвечает «да», не спрашивая
 * пушку. Здесь судится каждая очередная цель до траты предмета ({@link CannonPrint#print}) и пишется журнал. Печатает не
 * машина (мгновенная печать в творческом режиме): ответ не меняется.
 */
@Pseudo
@Mixin(targets = "com.simibubi.create.content.schematics.SchematicPrinter", remap = false)
abstract class CreateSchematicPrinterMixin {
    @Shadow public abstract BlockPos getCurrentTarget();

    @Inject(method = "shouldPlaceCurrent(Lnet/minecraft/world/level/Level;Lcom/simibubi/create/content/schematics/SchematicPrinter$PlacementPredicate;)Z",
        at = @At("RETURN"), cancellable = true, require = 0)
    private void rysclaims$print(Level level, @Coerce Object predicate, CallbackInfoReturnable<Boolean> cir) {
        if (level == null) return;
        boolean would = cir.getReturnValueZ();
        if (CannonPrint.print(getCurrentTarget(), level, would) != would) cir.setReturnValue(false);
    }
}
