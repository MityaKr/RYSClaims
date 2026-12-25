package works.repka.rysclaims.mixin.compat;

import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import works.repka.rysclaims.compat.create.CannonPrint;

/**
 * Снаряд пушки схем Create 6.0.10 (блок, пояс, сущность): перед {@code place} в {@code update} ещё раз судится место, снаряд
 * мог лететь из сохранения или землю заняли за время полёта. «Нельзя» отвечает «долетел» ({@code true}): пушка убирает
 * снаряд, ничего не поставив.
 */
@Pseudo
@Mixin(targets = "com.simibubi.create.content.schematics.cannon.LaunchedItem", remap = false)
abstract class CreateLaunchedItemMixin {
    @Inject(method = "update", cancellable = true, require = 0, at = @At(value = "INVOKE",
        target = "Lcom/simibubi/create/content/schematics/cannon/LaunchedItem;place(Lnet/minecraft/world/level/Level;)V"))
    private void rysclaims$land(Level level, CallbackInfoReturnable<Boolean> cir) {
        if (!CannonPrint.mayLand(this, level)) cir.setReturnValue(true);
    }
}
