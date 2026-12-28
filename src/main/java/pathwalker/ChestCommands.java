package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.fail;
import static pathwalker.GotoCommand.tell;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.StringArgument;

/** The /putaway, /sortchests and /transferstorage commands. */
final class ChestCommands {
    private final Config config;
    private final Walker walker;
    private final Waypoints waypoints;

    private ChestCommands(Config config, Walker walker, Waypoints waypoints) {
        this.config = config;
        this.walker = walker;
        this.waypoints = waypoints;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Config config, Walker walker, Waypoints waypoints) {
        ChestCommands commands = new ChestCommands(config, walker, waypoints);
        dispatcher.register(literal("putaway")
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(WaypointCommand.name(waypoints).executes(commands::putAway)));
        dispatcher.register(literal("sortchests")
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(WaypointCommand.name(waypoints).executes(commands::sort)));
        dispatcher.register(literal("transferstorage")
                .executes(c -> GotoCommand.usage(c.getSource(), "Moves everything in the chests around one waypoint to those around another. For example:",
                        "/transferstorage cave home  from cave to home. Both need a protected area, see /wp protect",
                        "/transferstorage stop  take back control"))
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(WaypointCommand.name(waypoints, "from").then(WaypointCommand.name(waypoints, "to").executes(commands::transfer))));
    }

    private int putAway(CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        Waypoints.Waypoint waypoint = area(context, waypoints);
        if (waypoint == null) {
            return 0;
        }
        if (!PutAwayJob.hasWork(source.getPlayer())) {
            return tell(source, "There is nothing to put away. What is in your hotbar stays with you.");
        }
        String name = StringArgument.getString(context, "name");
        walker.start(source.getClient(), new PutAwayJob(walker, config, name, waypoint));
        return tell(source, "Putting everything but your hotbar into the chests around " + name
                + ". Use /putaway stop to take back control.");
    }

    private int sort(CommandContext<FabricClientCommandSource> context) {
        Waypoints.Waypoint waypoint = area(context, waypoints);
        if (waypoint == null) {
            return 0;
        }
        String name = StringArgument.getString(context, "name");
        walker.start(context.getSource().getClient(), new SortJob(walker, name, waypoint));
        return tell(context.getSource(), "Sorting the chests around " + name + ". Use /sortchests stop to take back control.");
    }

    private int transfer(CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        String from = StringArgument.getString(context, "from"), to = StringArgument.getString(context, "to");
        if (from.equals(to)) {
            return fail(source, "Those are the same waypoint. Say where from and where to, such as /transferstorage cave home.");
        }
        Waypoints.Waypoint origin = area(context, waypoints, "from"), destination = origin == null ? null : area(context, waypoints, "to");
        if (destination == null) {
            return 0;
        }
        walker.start(source.getClient(), new TransferJob(walker, config, from, origin, to, destination));
        return tell(source, "Moving everything in the chests around " + from + " to those around " + to
                + ". Use /transferstorage stop to take back control.");
    }

    /** The waypoint named in the command. Tells the player and returns null when its chests can't be used. */
    static Waypoints.Waypoint area(CommandContext<FabricClientCommandSource> context, Waypoints waypoints) {
        return area(context, waypoints, "name");
    }

    static Waypoints.Waypoint area(CommandContext<FabricClientCommandSource> context, Waypoints waypoints, String argument) {
        Waypoints.Waypoint waypoint = WaypointCommand.find(context, waypoints, argument);
        return waypoint == null ? null : area(context.getSource(), waypoint, StringArgument.getString(context, argument));
    }

    /** The same for a waypoint that is known by its name. */
    static Waypoints.Waypoint area(FabricClientCommandSource source, Waypoints waypoints, String name) {
        Waypoints.Waypoint waypoint = waypoints.here(source.getClient()).get(name);
        if (waypoint == null) {
            fail(source, "There is no waypoint called " + name + ". Add it with /wp add " + name + ".");
            return null;
        }
        return area(source, waypoint, name);
    }

    private static Waypoints.Waypoint area(FabricClientCommandSource source, Waypoints.Waypoint waypoint, String name) {
        LocalPlayer player = source.getPlayer();
        if (player.isSpectator() || Boating.isStuckIn(player)) {
            fail(source, "I can't use chests while you are spectating or riding something.");
            return null;
        }
        if (!waypoint.isProtecting()) {
            fail(source, "There is no protected area around " + name + ", so I don't know which chests to use. Set it with /wp protect "
                    + name + " 10, for example.");
            return null;
        }
        return waypoint;
    }
}
