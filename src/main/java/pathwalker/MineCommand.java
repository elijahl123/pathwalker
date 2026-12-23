package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.fail;
import static pathwalker.GotoCommand.tell;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;

/** The /mine command. */
final class MineCommand {
    private final Config config;
    private final Walker walker;
    private final Waypoints waypoints;

    private MineCommand(Config config, Walker walker, Waypoints waypoints) {
        this.config = config;
        this.walker = walker;
        this.waypoints = waypoints;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Config config, Walker walker,
                         Waypoints waypoints) {
        MineCommand command = new MineCommand(config, walker, waypoints);
        dispatcher.register(literal("mine")
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(argument("block", new BlockArgument()).suggests(GotoCommand::suggestBlocks)
                        .then(argument("amount", IntegerArgument.integer(1))
                                .executes(c -> command.mine(c, null, null))
                                .then(literal("return").then(WaypointCommand.name(waypoints)
                                        .executes(command::mineAndReturn))))));
    }

    private int mineAndReturn(CommandContext<FabricClientCommandSource> context) {
        Waypoints.Waypoint waypoint = WaypointCommand.find(context, waypoints);
        return waypoint == null ? 0 : mine(context, StringArgument.getString(context, "name"), waypoint);
    }

    private int mine(CommandContext<FabricClientCommandSource> context, String home, Waypoints.Waypoint waypoint) {
        FabricClientCommandSource source = context.getSource();
        LocalPlayer player = source.getPlayer();
        String name = context.getArgument("block", String.class);
        if (player.isSpectator() || player.isPassenger()) {
            return fail(source, "I can't mine while you are spectating or riding something.");
        }
        if (!config.breaking || !player.mayBuild()) {
            return fail(source, config.breaking ? "You can't break blocks in this game mode."
                    : "Breaking blocks is off. Turn it on with /goto set breaking true.");
        }
        Set<Block> blocks = blocks(name);
        blocks.removeIf(b -> b instanceof LiquidBlock || b.defaultBlockState().isAir()
                || b.defaultBlockState().getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) < 0);
        if (blocks.isEmpty()) {
            return fail(source, name + " can't be mined.");
        }
        Predicate<BlockState> isProtected = WorldView.protection(config);
        // Protecting an ore by name also means not going for its deepslate kind instead.
        boolean named = config.protectedBlocks.contains(name);
        blocks.removeIf(b -> isProtected.test(b.defaultBlockState()));
        if (named || blocks.isEmpty()) {
            return fail(source, name + " is protected. See /goto protect list.");
        }
        blocks.removeIf(b -> !Tools.canHarvest(player, b.defaultBlockState()));
        if (blocks.isEmpty()) {
            return fail(source, "You don't have a tool that gets drops from " + name + ".");
        }
        int amount = IntegerArgument.getInteger(context, "amount");
        Target back = waypoint == null ? null : waypoint.target(home);
        walker.start(source.getClient(), new MiningJob(walker, config, waypoints, name, Set.copyOf(blocks), amount, back));
        return tell(source, "Mining " + amount + " " + name + (home == null ? "" : ", then returning to " + home)
                + ". Use /mine stop to take back control.");
    }

    /** All blocks a name stands for. An ore includes its deepslate kind. */
    static Set<Block> blocks(String name) {
        Predicate<BlockState> matcher = BlockMatcher.matcher(name);
        if (name.endsWith("_ore")) {
            matcher = matcher.or(BlockMatcher.matcher(name.replace(":", ":deepslate_")));
        }
        Set<Block> blocks = new HashSet<>();
        for (Block block : BuiltInRegistries.BLOCK) {
            if (matcher.test(block.defaultBlockState())) {
                blocks.add(block);
            }
        }
        return blocks;
    }
}
