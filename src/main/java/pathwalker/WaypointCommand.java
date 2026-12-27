package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.fail;
import static pathwalker.GotoCommand.tell;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Blocks;
import pathwalker.core.Pos;

/** The /wp command. It is not called /waypoint because Minecraft has a command with that name. */
final class WaypointCommand {
    private static final int MAX_PROTECT = 100_000;

    private final Walker walker;
    private final Waypoints waypoints;

    private WaypointCommand(Walker walker, Waypoints waypoints) {
        this.walker = walker;
        this.waypoints = waypoints;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Walker walker, Waypoints waypoints) {
        WaypointCommand command = new WaypointCommand(walker, waypoints);
        dispatcher.register(literal("wp")
                .executes(c -> GotoCommand.usage(c.getSource(), "Waypoints are places with a name. For example:",
                        "/wp add home  names the place where you stand",
                        "/wp add mine 120 12 -340  names a place by its coordinates",
                        "/wp list  shows them all. /wp remove home takes one away",
                        "/wp protect home 10  nothing is broken within 10 blocks of it",
                        "/goto home  walks there"))
                .then(literal("add").then(argument("name", StringArgument.word())
                        .executes(command::addHere)
                        .then(argument("position", BlockPosArgument.blockPos()).executes(command::addAt))))
                .then(literal("remove").then(name(waypoints).executes(command::remove)))
                .then(literal("protect").then(name(waypoints)
                        .then(literal("off").executes(c -> command.protect(c, 0, 0)))
                        .then(argument("x", IntegerArgument.integer(1, MAX_PROTECT))
                                .executes(c -> command.protect(c, IntegerArgument.getInteger(c, "x"),
                                        IntegerArgument.getInteger(c, "x")))
                                .then(argument("z", IntegerArgument.integer(1, MAX_PROTECT))
                                        .executes(c -> command.protect(c, IntegerArgument.getInteger(c, "x"),
                                                IntegerArgument.getInteger(c, "z")))))))
                .then(literal("chests").then(name(waypoints).executes(command::chests)
                        .then(literal("forget").executes(command::forget))))
                .then(literal("list").executes(command::list)));
    }

    /** An argument called "name" that suggests the waypoints of this world. */
    static RequiredArgumentBuilder<FabricClientCommandSource, String> name(Waypoints waypoints) {
        return name(waypoints, "name");
    }

    static RequiredArgumentBuilder<FabricClientCommandSource, String> name(Waypoints waypoints, String argument) {
        return argument(argument, StringArgument.word()).suggests((c, b) ->
                SuggestionContext.suggest(waypoints.here(c.getSource().getClient()).keySet(), b));
    }

    /** What to say about a waypoint that isn't there: the one that was probably meant, or how to add it. */
    static String missing(CommandContext<FabricClientCommandSource> context, Waypoints waypoints, String name) {
        String hint = pathwalker.core.Guess.hint(name, waypoints.here(context.getSource().getClient()).keySet());
        return "There is no waypoint called " + name + "." + (hint.isEmpty() ? " Add it where you stand with /wp add " + name + "." : hint);
    }

    /** The waypoint named in the command. Tells the player and returns null when it can't be travelled to. */
    static Waypoints.Waypoint find(CommandContext<FabricClientCommandSource> context, Waypoints waypoints) {
        return find(context, waypoints, "name");
    }

    static Waypoints.Waypoint find(CommandContext<FabricClientCommandSource> context, Waypoints waypoints, String argument) {
        String name = StringArgument.getString(context, argument);
        Waypoints.Waypoint waypoint = waypoints.here(context.getSource().getClient()).get(name);
        if (waypoint == null) {
            fail(context.getSource(), missing(context, waypoints, name));
            return null;
        }
        if (!waypoint.isHere(context.getSource().getClient())) {
            fail(context.getSource(), name + " is in another dimension (" + waypoint.dimension() + "). Go there first.");
            return null;
        }
        return waypoint;
    }

    private int addHere(CommandContext<FabricClientCommandSource> context) {
        LocalPlayer player = context.getSource().getPlayer();
        if (!player.onGround() && !player.isInWater() && !player.onClimbable()) {
            return fail(context.getSource(), "Stand on something first, or give coordinates.");
        }
        return add(context, Walker.feet(player));
    }

    private int addAt(CommandContext<FabricClientCommandSource> context) {
        Pos p = GotoCommand.readPosition(context);
        return p == null ? 0 : add(context, p);
    }

    private int add(CommandContext<FabricClientCommandSource> context, Pos p) {
        String name = StringArgument.getString(context, "name");
        Waypoints.Waypoint old = waypoints.put(context.getSource().getClient(), name, p);
        String at = p.x() + " " + p.y() + " " + p.z();
        walker.replan(context.getSource().getClient());
        return tell(context.getSource(), old == null ? "Waypoint " + name + " added at " + at + "."
                : "Waypoint " + name + " moved from " + old + " to " + at + "."
                + (old.isProtecting() ? " Its protected area moved with it." : ""));
    }

    private int protect(CommandContext<FabricClientCommandSource> context, int x, int z) {
        String name = StringArgument.getString(context, "name");
        if (!waypoints.here(context.getSource().getClient()).containsKey(name)) {
            return fail(context.getSource(), missing(context, waypoints, name));
        }
        Waypoints.Waypoint changed = waypoints.protect(context.getSource().getClient(), name, x, z);
        walker.replan(context.getSource().getClient());
        return tell(context.getSource(), changed.isProtecting()
                ? "I will break nothing around " + name + ", at any height: " + changed.area() + "."
                : "The area around " + name + " is not protected any more.");
    }

    /** Tells what is remembered about the chests, crafting tables and furnaces around a waypoint. */
    private int chests(CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        Waypoints.Waypoint area = area(context);
        if (area == null) {
            return 0;
        }
        String name = StringArgument.getString(context, "name");
        Stock stock = PathwalkerClient.stock;
        stock.refresh(source.getClient(), source.getPlayer(), area);
        List<Chests.Chest> chests = stock.chests(source.getClient(), area);
        int all = chests.size(), unseen = stock.unseen(chests);
        Map<Item, Integer> items = stock.items(source.getClient(), area);
        tell(source, "Around " + name + " I know of " + all + (all == 1 ? " chest, barrel or shulker box" : " chests, barrels and shulker boxes") + (unseen == 0 ? "" : ", " + unseen + " of them not opened yet") + ", "
                + count(stock.stations(source.getClient(), area, Blocks.CRAFTING_TABLE).size(), "crafting table") + " and "
                + count(stock.stations(source.getClient(), area, Blocks.FURNACE).size(), "furnace") + ".");
        return items.isEmpty() ? 1 : tell(source, "In the chests: " + FetchJob.most(items) + ".");
    }

    private int forget(CommandContext<FabricClientCommandSource> context) {
        Waypoints.Waypoint area = area(context);
        if (area == null) {
            return 0;
        }
        PathwalkerClient.stock.forget(context.getSource().getClient(), area);
        return tell(context.getSource(), "I forgot what is in the chests around " + StringArgument.getString(context, "name") + " and will look again.");
    }

    private Waypoints.Waypoint area(CommandContext<FabricClientCommandSource> context) {
        Waypoints.Waypoint area = find(context, waypoints);
        if (area != null && !area.isProtecting()) {
            String name = StringArgument.getString(context, "name");
            fail(context.getSource(), "There is no protected area around " + name + ". Set it with /wp protect " + name + " 10, for example.");
            return null;
        }
        return area;
    }

    private static String count(int count, String what) {
        return count + " " + what + (count == 1 ? "" : "s");
    }

    private int remove(CommandContext<FabricClientCommandSource> context) {
        String name = StringArgument.getString(context, "name");
        if (!waypoints.remove(context.getSource().getClient(), name)) {
            return fail(context.getSource(), missing(context, waypoints, name));
        }
        walker.replan(context.getSource().getClient());
        return tell(context.getSource(), "Waypoint " + name + " removed.");
    }

    private int list(CommandContext<FabricClientCommandSource> context) {
        Map<String, Waypoints.Waypoint> all = waypoints.here(context.getSource().getClient());
        if (all.isEmpty()) {
            return tell(context.getSource(), "No waypoints in this world yet. Add one with /wp add <name>.");
        }
        all.forEach((name, w) -> tell(context.getSource(), name + ": " + w
                + (w.isHere(context.getSource().getClient()) ? "" : " (" + w.dimension() + ")")
                + (w.isProtecting() ? ", protected " + w.area() : "")));
        return all.size();
    }
}
