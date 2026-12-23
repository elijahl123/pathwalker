package pathwalker.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pathwalker.Drawing;

/** Leaves out drawing the screen, which takes most of the time of a test on a machine without a graphics card. */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    @Shadow @Final private DeltaTracker.Timer deltaTracker;
    @Shadow @Final public GameRenderer gameRenderer;
    @Shadow public ClientLevel level;
    @Shadow @Final public Gui gui;

    @Shadow
    private void pick(float partialTicks) {
        throw new AssertionError();
    }

    @Inject(method = "renderFrame", at = @At("HEAD"), cancellable = true)
    private void skipDrawing(boolean advanceGameTime, CallbackInfo info) {
        if (Drawing.enabled || !advanceGameTime || level == null || gui.overlay() != null) {
            return;
        }
        // What the game itself needs from a frame: light, and what the player looks at.
        deltaTracker.advanceRealTime(Util.getMillis());
        gui.update(deltaTracker);
        level.update();
        gameRenderer.update(deltaTracker);
        pick(deltaTracker.getGameTimeDeltaPartialTick(false));
        info.cancel();
    }
}
