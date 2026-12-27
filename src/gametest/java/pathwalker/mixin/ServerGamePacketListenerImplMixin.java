package pathwalker.mixin;

import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pathwalker.Refusing;

/**
 * Passes over a placed block the way the server does when the player is out of its reach as the server sees it: the
 * click is acknowledged, nothing is placed and nothing is said about the inventory.
 */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class ServerGamePacketListenerImplMixin {
    @Shadow public ServerPlayer player;

    @Shadow
    public abstract void ackBlockChangesUpTo(int sequence);

    @Inject(method = "handleUseItemOn", at = @At("HEAD"), cancellable = true)
    private void passOver(ServerboundUseItemOnPacket packet, CallbackInfo info) {
        if (Refusing.left > 0 && player.level().getServer().isSameThread()) {
            Refusing.left--;
            ackBlockChangesUpTo(packet.sequence());
            info.cancel();
        }
    }
}
