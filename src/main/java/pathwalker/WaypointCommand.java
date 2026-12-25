package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.fail;
import static pathwalker.GotoCommand.tell;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import java.util.Map;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.suggestions.SuggestionContext;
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

    /** The waypoint named in the command. Tells the player and returns null when it can't be travelled to. */
    static Waypoints.Waypoint find(CommandContext<FabricClientCommandSource> context, Waypoints waypoints) {
        return find(context, waypoints, "name");
    }

    static Waypoints.Waypoint find(CommandContext<FabricClientCommandSource> context, Waypoints waypoints, String argument) {
        String name = StringArgument.getString(context, argument);
        Waypoints.Waypoint waypoint = waypoints.here(context.getSource().getClient()).get(name);
        if (waypoint == null) {
            fail(context.getSource(), "There is no waypoint called " + name + ". Add it with /wp add " + name + ".");
            return null;
        }
        if (!waypoint.isHere(context.getSource().getClient())) {
            fail(context.getSource(), name + " is in another dimension (" + waypoint.dimension() + ").");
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
            return fail(context.getSource(), "There is no waypoint called " + name + ". Add it with /wp add " + name + ".");
        }
        Waypoints.Waypoint changed = waypoints.protect(context.getSource().getClient(), name, x, z);
        walker.replan(context.getSource().getClient());
        return tell(context.getSource(), changed.isProtecting()
                ? "I will break nothing around " + name + ", at any height: " + changed.area() + "."
                : "The area around " + name + " is not protected any more.");
    }

    private int remove(CommandContext<FabricClientCommandSource> context) {
        String name = StringArgument.getString(context, "name");
        if (!waypoints.remove(context.getSource().getClient(), name)) {
            return fail(context.getSource(), "There is no waypoint called " + name + ".");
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
