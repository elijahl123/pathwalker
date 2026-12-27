package pathwalker.mixin;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pathwalker.Gate;
import pathwalker.Refused;

/**
 * Asks {@link Gate} before a block is broken or placed, and tells {@link Refused} about every click on a block, so that
 * it can see when the server didn't take one.
 */
@Mixin(MultiPlayerGameMode.class)
public abstract class MultiPlayerGameModeMixin {
    @Inject(method = {"startDestroyBlock", "continueDestroyBlock"}, at = @At("HEAD"), cancellable = true)
    private void pathwalker$beforeBreaking(BlockPos pos, Direction side, CallbackInfoReturnable<Boolean> info) {
        if (!Gate.mayBreak(pos)) {
            info.setReturnValue(false);
        }
    }

    @Inject(method = "useItemOn", at = @At("HEAD"), cancellable = true)
    private void pathwalker$beforeUse(LocalPlayer player, InteractionHand hand, BlockHitResult hit, CallbackInfoReturnable<InteractionResult> info) {
        InteractionResult instead = Gate.beforeUse(player, hand, hit);
        if (instead != null) {
            info.setReturnValue(instead);
            return;
        }
        Refused.before(player, hand, hit);
    }

    @Inject(method = "useItemOn", at = @At("RETURN"))
    private void pathwalker$afterUse(LocalPlayer player, InteractionHand hand, BlockHitResult hit, CallbackInfoReturnable<InteractionResult> info) {
        Gate.afterUse(info.getReturnValue());
        Refused.after(player, hand);
    }

    @Inject(method = "useItem", at = @At("HEAD"), cancellable = true)
    private void pathwalker$beforeUseItem(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> info) {
        if (!Gate.mayUseItem()) {
            info.setReturnValue(InteractionResult.FAIL);
        }
    }
}
