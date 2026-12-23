package pathwalker.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pathwalker.Drawing;

/** Lets game time pass as fast as the computer can work it out. The client and server still tick in turn. */
@Mixin(DeltaTracker.Timer.class)
abstract class TimerMixin {
    @Shadow private float deltaTicks;
    @Shadow private float deltaTickResidual;
    @Shadow private long lastMs;

    @Inject(method = "advanceGameTime", at = @At("HEAD"), cancellable = true)
    private void tickEveryTime(long currentMs, CallbackInfoReturnable<Integer> info) {
        if (!Drawing.enabled && Minecraft.getInstance().level != null) {
            lastMs = currentMs;
            deltaTicks = 1;
            deltaTickResidual = 0;
            info.setReturnValue(1);
        }
    }
}
