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
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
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
                .executes(c -> GotoCommand.usage(c.getSource(), "What to mine, and how many to end up with? For example:",
                        "/mine iron_ore 12  until you carry 12 raw iron",
                        "/mine #logs 32 return home  any kind of log, then walk to the waypoint home",
                        "/mine stop  take back control"))
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(argument("block", new BlockArgument()).suggests(GotoCommand::suggestBlocks)
                        .executes(c -> GotoCommand.fail(c.getSource(), "How many? Put the number after it, such as /mine "
                                + c.getArgument("block", String.class).replace("minecraft:", "") + " 16."))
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
        if (player.isSpectator() || Boating.isStuckIn(player)) {
            return fail(source, "I can't mine while you are spectating or riding something. Get off or change the game mode first.");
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
        if (config.countItems && !player.getAbilities().instabuild) {
            blocks.addAll(Plenty.sources(player, blocks));
        }
        Predicate<BlockState> isProtected = WorldView.protection(config);
        // Protecting an ore by name also means not going for its deepslate kind instead.
        boolean named = config.protectedBlocks.contains(name);
        blocks.removeIf(b -> isProtected.test(b.defaultBlockState()));
        if (named || blocks.isEmpty()) {
            return fail(source, name + " is protected. See /goto protect list.");
        }
        int amount = IntegerArgument.getInteger(context, "amount");
        Set<Item> items = config.countItems && !player.getAbilities().instabuild ? items(player, blocks) : null;
        String what = items != null && items.size() == 1 ? Recipes.name(items.iterator().next()) : name;
        int carried = items == null ? 0 : MiningJob.carried(player, items);
        if (items != null && carried >= amount) {
            return tell(source, "You already have " + carried + " " + what + ", so there is no need to mine any.");
        }
        blocks.removeIf(b -> !Tools.canHarvest(player, b.defaultBlockState()));
        if (blocks.isEmpty()) {
            return fail(source, "You don't have a tool that gets drops from " + name + ". Get the tool it takes first. For ore that is a better pickaxe, such as /craft iron_pickaxe.");
        }
        Target back = waypoint == null ? null : waypoint.target(home);
        walker.start(source.getClient(), new MiningJob(walker, config, waypoints, what, Set.copyOf(blocks), items,
                amount, back));
        return tell(source, "Mining " + (items == null ? "" : "until you have ") + amount + " " + what + (home == null ? "" : ", then returning to " + home)
                + ". Use /mine stop to take back control.");
    }

    /** What to count when mining these blocks, or null when it isn't sure what one of them drops. */
    private static Set<Item> items(LocalPlayer player, Set<Block> blocks) {
        Drops.read(blocks);
        Set<Item> items = new HashSet<>();
        for (Block block : blocks) {
            Item item = Drops.of(block);
            BlockState state = block.defaultBlockState();
            if (item != null && Tools.canHarvest(player, state) && !Tools.canHarvest(player, state, true)) {
                // With nothing but Silk Touch, the block itself is what drops.
                item = block.asItem();
            }
            if (item == null || item == Items.AIR) {
                return null;
            }
            items.add(item);
        }
        return items;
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
