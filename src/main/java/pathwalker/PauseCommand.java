package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.CommandDispatcher;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** The /pause and /resume commands, and a key that does both. */
final class PauseCommand {
    private static KeyMapping key;

    private final Walker walker;
    private final Procedure procedure;
    private boolean down;

    PauseCommand(Walker walker, Procedure procedure) {
        this.walker = walker;
        this.procedure = procedure;
        key = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.pathwalker.pause", InputConstants.KEY_K,
                KeyMapping.Category.register(Identifier.fromNamespaceAndPath("pathwalker", "main"))));
    }

    void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(literal("pause").executes(c -> pause(c.getSource().getClient())));
        dispatcher.register(literal("resume").executes(c -> resume(c.getSource().getClient())));
    }

    /** Which key to press instead of the command, for a message. Empty when the player has taken it away. */
    static String keyText() {
        return key.isUnbound() ? "" : " or the " + key.getTranslatedKeyMessage().getString() + " key";
    }

    private boolean isBusy() {
        return walker.active() || procedure.active() && !procedure.isPaused();
    }

    void tick(Minecraft client) {
        boolean pressed = false;
        while (key.consumeClick()) {
            pressed = true;
        }
        // The game takes no notice of the key while a screen is open, such as a chest that is being sorted.
        InputConstants.Key bound = KeyMappingHelper.getBoundKeyOf(key);
        boolean now = !key.isUnbound() && bound.getType() == InputConstants.Type.KEYBOARD && walker.isUsing(client.gui.screen())
                && InputConstants.isKeyDown(bound.getValue());
        pressed |= now && !down;
        down = now;
        if (client.player == null || client.level == null) {
            return;
        }
        if (pressed) {
            if (isBusy()) {
                pause(client);
            } else if (walker.pausedTitle() != null) {
                resume(client);
            }
        }
        if (walker.isPausing() && !walker.active()) {
            // A step was just finished.
            walker.pause();
            if (isBusy()) {
                procedure.putOff(client);
            }
        }
    }

    private int pause(Minecraft client) {
        if (walker.active()) {
            walker.pause();
            client.gui.hud.setOverlayMessage(Component.literal("Pausing"), false);
            return 1;
        }
        if (isBusy()) {
            procedure.putOff(client);
            return 1;
        }
        Walker.say(client, walker.pausedTitle() == null ? "There is nothing to pause." : "Paused already: " + walker.pausedTitle() + ". Go on with /resume.");
        return 0;
    }

    private int resume(Minecraft client) {
        String problem = isBusy() && !walker.active() ? "I'm still busy with a procedure. Pause or stop that first." : walker.resume(client);
        if (problem != null) {
            Walker.say(client, problem, ChatFormatting.RED);
        }
        return problem == null ? 1 : 0;
    }
}
