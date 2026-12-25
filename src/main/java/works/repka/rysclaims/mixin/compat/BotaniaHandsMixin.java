package works.repka.rysclaims.mixin.compat;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import works.repka.rysclaims.compat.Hands;
import works.repka.rysclaims.server.Machines;

/**
 * Предметы Botania Revived 2.0.2 (скептик 25.12, П2): жезл земель, рожки, жезл смены коры, жезл глубин и осколок Лапуты
 * меняют блоки по площади или за 32 блока без событий и {@code mayInteract}. Чужой блок пропускается, мана за него не
 * уходит. Осколок хозяина не помнит: место это блок, по которому кликнули, правила как у машины.
 */
@Pseudo
@Mixin(targets = {
    "velrondevs.botania.common.item.rod.TerraFirmaRodItem",
    "velrondevs.botania.common.item.HornItem",
    "velrondevs.botania.common.item.rod.ShiftingCrustRodItem",
    "velrondevs.botania.common.item.rod.MoltenCoreRodItem",
    "velrondevs.botania.common.item.LaputaShardItem"
}, remap = false)
abstract class BotaniaHandsMixin {
    /** Чужой блок виден жезлу земель бедроком: ни срыть его, ни засыпать место. */
    @WrapOperation(method = "terraform", require = 0, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState rysclaims$terraform(Level level, BlockPos pos, Operation<BlockState> original, @Local(argsOnly = true) Player player) {
        return Hands.may(player, level, pos) ? original.call(level, pos) : Blocks.BEDROCK.defaultBlockState();
    }

    @ModifyReturnValue(method = "canHarvest", at = @At("RETURN"), require = 0)
    private static boolean rysclaims$horn(boolean can, @Local(argsOnly = true) Level level, @Local(argsOnly = true) BlockPos pos,
                                          @Local(argsOnly = true) LivingEntity user) {
        return can && Hands.may(user, level, pos);
    }

    @Inject(method = "exchange", at = @At("HEAD"), cancellable = true, require = 0)
    private void rysclaims$exchange(Level level, Player player, BlockPos pos, ItemStack rod, Item replacement, CallbackInfoReturnable<Integer> cir) {
        if (!Hands.may(player, level, pos)) cir.setReturnValue(0);
    }

    @ModifyExpressionValue(method = "onUseTick", require = 0, at = @At(value = "INVOKE",
        target = "Lvelrondevs/botania/common/item/equipment/tool/ToolCommons;raytraceFromEntity(Lnet/minecraft/world/entity/Entity;DZ)Lnet/minecraft/world/phys/BlockHitResult;"))
    private BlockHitResult rysclaims$smelt(BlockHitResult hit, @Local(argsOnly = true) Level level, @Local(argsOnly = true) LivingEntity user) {
        if (hit.getType() != HitResult.Type.BLOCK || Hands.may(user, level, hit.getBlockPos())) return hit;
        return BlockHitResult.miss(hit.getLocation(), hit.getDirection(), hit.getBlockPos());
    }

    @WrapOperation(method = "spawnNextBurst(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/item/ItemStack;ZD)V",
        require = 0, at = @At(value = "INVOKE",
        target = "Lvelrondevs/botania/common/item/LaputaShardItem;canMove(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean rysclaims$laputa(BlockState state, Level level, BlockPos pos, Operation<Boolean> original, @Local(argsOnly = true) BlockPos from) {
        return original.call(state, level, pos) && Machines.at(level, from, null, pos, "botania:laputa_shard", Machines.FAR);
    }
}
