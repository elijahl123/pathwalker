package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.tell;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.commands.arguments.DoubleArgument;

/** The /guard command. */
final class GuardCommand {
    private GuardCommand() { }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Config config) {
        // Three blocks is as far as a player can hit.
        dispatcher.register(literal("guard").executes(c -> show(c, config))
                .then(literal("on").executes(c -> set(c, config, true)))
                .then(literal("off").executes(c -> set(c, config, false)))
                .then(literal("radius").then(argument("blocks", DoubleArgument.doubleArg(1, 3)).executes(c -> {
                    config.guardRadius = DoubleArgument.getDouble(c, "blocks");
                    config.save();
                    return show(c, config);
                }))));
    }

    private static int set(CommandContext<FabricClientCommandSource> context, Config config, boolean on) {
        config.guard = on;
        config.save();
        if (on && Tools.weapon(context.getSource().getPlayer(), false) < 0) {
            tell(context.getSource(), "You have no sword yet, and I only hit with a sword.");
        }
        return show(context, config);
    }

    private static int show(CommandContext<FabricClientCommandSource> context, Config config) {
        return tell(context.getSource(), config.guard
                ? "The guard is on: I hit hostile mobs within " + config.guardRadius + " blocks." : "The guard is off.");
    }
}
