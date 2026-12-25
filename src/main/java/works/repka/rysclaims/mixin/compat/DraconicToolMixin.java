package works.repka.rysclaims.mixin.compat;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import works.repka.rysclaims.compat.Hands;

/**
 * Копание по площади у инструментов Draconic Evolution 3.1.4 (скептик 25.12, П2): соседние блоки ломает
 * {@code BlockToStackHelper} из Brandon's Core без {@code BreakEvent} (событие есть только у блока под прицелом). Чужой
 * блок остаётся на месте, добычи с него нет.
 */
@Pseudo
@Mixin(targets = "com.brandon3055.brandonscore.inventory.BlockToStackHelper", remap = false)
abstract class DraconicToolMixin {
    @Inject(method = "breakAndCollectWithPlayer(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;)Ljava/util/List;",
        at = @At("HEAD"), cancellable = true, require = 0)
    private static void rysclaims$area(Level level, BlockPos pos, Player player, CallbackInfoReturnable<List<ItemStack>> cir) {
        if (!Hands.may(player, level, pos)) cir.setReturnValue(new ArrayList<>());
    }
}
