package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.fail;
import static pathwalker.GotoCommand.tell;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import java.util.Set;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.world.level.block.Block;

/** The /expose command. */
final class ExposeCommand {
    private final Exposer exposer;

    private ExposeCommand(Exposer exposer) {
        this.exposer = exposer;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Exposer exposer) {
        ExposeCommand command = new ExposeCommand(exposer);
        dispatcher.register(literal("expose")
                .executes(command::list)
                .then(literal("list").executes(command::list))
                .then(literal("off").executes(command::clear)
                        .then(argument("block", new BlockArgument())
                                .suggests((c, b) -> SuggestionContext.suggest(exposer.kinds().keySet(), b))
                                .executes(command::remove)))
                .then(argument("block", new BlockArgument()).suggests(GotoCommand::suggestBlocks).executes(command::add)));
    }

    private int add(CommandContext<FabricClientCommandSource> context) {
        String name = context.getArgument("block", String.class);
        Set<Block> blocks = MineCommand.blocks(name);
        blocks.removeIf(b -> b.defaultBlockState().isAir());
        if (blocks.isEmpty()) {
            return fail(context.getSource(), Exposer.title(name) + " can't be seen anywhere.");
        }
        return tell(context.getSource(), "Lighting up " + Exposer.title(name) + " in " + exposer.add(name, blocks).title()
                + ". Use /expose off to stop.");
    }

    private int remove(CommandContext<FabricClientCommandSource> context) {
        String name = context.getArgument("block", String.class);
        return exposer.remove(name) ? tell(context.getSource(), "No longer lighting up " + Exposer.title(name) + ".")
                : fail(context.getSource(), Exposer.title(name) + " is not lit up.");
    }

    private int clear(CommandContext<FabricClientCommandSource> context) {
        exposer.clear();
        return tell(context.getSource(), "Nothing is lit up any more.");
    }

    private int list(CommandContext<FabricClientCommandSource> context) {
        return tell(context.getSource(), exposer.kinds().isEmpty() ? "Nothing is lit up. Try /expose chest."
                : "Lit up: " + exposer.kinds().entrySet().stream().map(e -> Exposer.title(e.getKey()) + " in " + e.getValue().title())
                        .collect(Collectors.joining(", ")) + ".");
    }
}
