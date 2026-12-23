package pathwalker.mixin;

import net.minecraft.client.resources.model.sprite.AtlasManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pathwalker.Drawing;

/** Animated textures pile up on the graphics side when no frame is ever finished. */
@Mixin(AtlasManager.class)
abstract class AtlasManagerMixin {
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void skipAnimation(CallbackInfo info) {
        if (!Drawing.enabled) {
            info.cancel();
        }
    }
}
