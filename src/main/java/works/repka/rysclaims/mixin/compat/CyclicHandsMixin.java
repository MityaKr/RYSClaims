package works.repka.rysclaims.mixin.compat;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import works.repka.rysclaims.compat.Hands;

/**
 * Предметы Cyclic 1.14.2 (скептик 25.12, П2): скипетры строительства и замены и жезл перемешивания меняют квадрат до 9 на 9
 * прямо в обработчике пакета (позицию называет клиент), карта формы строит вокруг игрока. Событий нет. Чужие клетки
 * выбрасываются до работы: предметы и энергия на них не тратятся.
 */
@Pseudo
@Mixin(targets = {
    "com.lothrazar.cyclic.item.builder.PacketSwapBlock",
    "com.lothrazar.cyclic.item.random.PacketRandomize",
    "com.lothrazar.cyclic.item.datacard.ShapeCard"
}, remap = false)
abstract class CyclicHandsMixin {
    @ModifyExpressionValue(method = "lambda$handle$0", require = 0, at = {
        @At(value = "INVOKE", target = "Lcom/lothrazar/cyclic/item/builder/PacketSwapBlock;getSelectedBlocks(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lcom/lothrazar/cyclic/item/builder/BuilderActionType;Lnet/minecraft/core/Direction;Lcom/lothrazar/cyclic/item/builder/BuildStyle;)Ljava/util/List;"),
        @At(value = "INVOKE", target = "Lcom/lothrazar/cyclic/item/random/RandomizerItem;getPlaces(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;Lnet/minecraft/world/item/ItemStack;)Ljava/util/List;")
    })
    private static List<BlockPos> rysclaims$cells(List<BlockPos> cells, @Local(argsOnly = true) IPayloadContext ctx) {
        Player player = ctx.player();
        return Hands.keep(player, player.level(), cells, new ArrayList<BlockPos>());
    }

    @WrapOperation(method = "use", require = 0, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;isEmptyBlock(Lnet/minecraft/core/BlockPos;)Z"))
    private boolean rysclaims$shape(Level level, BlockPos pos, Operation<Boolean> original, @Local(argsOnly = true) Player player) {
        return original.call(level, pos) && Hands.may(player, level, pos);
    }
}
