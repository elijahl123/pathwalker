package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.fail;
import static pathwalker.GotoCommand.tell;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;

/** The /farm command. */
final class FarmCommand {
    private final Config config;
    private final Walker walker;
    private final Waypoints waypoints;

    private FarmCommand(Config config, Walker walker, Waypoints waypoints) {
        this.config = config;
        this.walker = walker;
        this.waypoints = waypoints;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Config config, Walker walker,
                         Waypoints waypoints) {
        FarmCommand command = new FarmCommand(config, walker, waypoints);
        dispatcher.register(literal("farm")
                .executes(c -> GotoCommand.usage(c.getSource(), "Which field? Name a waypoint in it. For example:",
                        "/farm field  harvests and replants the protected area around the waypoint field",
                        "/farm field 12  12 blocks around it instead",
                        "/farm field return home  then walks to the waypoint home",
                        "/farm stop  take back control"))
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(WaypointCommand.name(waypoints)
                        .executes(c -> command.farm(c, 0, false))
                        .then(literal("return").then(WaypointCommand.name(waypoints, "home")
                                .executes(c -> command.farm(c, 0, true))))
                        .then(argument("radius", IntegerArgument.integer(1, FarmJob.MAX_RADIUS))
                                .executes(c -> command.farm(c, IntegerArgument.getInteger(c, "radius"), false))
                                .then(literal("return").then(WaypointCommand.name(waypoints, "home")
                                        .executes(c -> command.farm(c, IntegerArgument.getInteger(c, "radius"), true)))))));
    }

    /** @param radius how far around the waypoint to harvest, or 0 for its protected area */
    private int farm(CommandContext<FabricClientCommandSource> context, int radius, boolean returns) {
        FabricClientCommandSource source = context.getSource();
        LocalPlayer player = source.getPlayer();
        Waypoints.Waypoint field = WaypointCommand.find(context, waypoints);
        Waypoints.Waypoint back = field != null && returns ? WaypointCommand.find(context, waypoints, "home") : null;
        if (field == null || returns && back == null) {
            return 0;
        }
        if (player.isSpectator() || Boating.isStuckIn(player)) {
            return fail(source, "I can't farm while you are spectating or riding something. Get off or change the game mode first.");
        }
        if (!config.breaking || !player.mayBuild()) {
            return fail(source, config.breaking ? "You can't break blocks in this game mode."
                    : "Breaking blocks is off. Turn it on with /goto set breaking true.");
        }
        String name = StringArgument.getString(context, "name");
        String home = returns ? StringArgument.getString(context, "home") : null;
        Waypoints.Waypoint area = FarmJob.area(field, radius);
        walker.start(source.getClient(), new FarmJob(walker, config, name, area, back == null ? null : back.target(home)));
        return tell(source, "Harvesting and replanting around " + name + " (" + area.area() + ")" + (home == null ? "" : ", then returning to " + home)
                + ". Use /farm stop to take back control.");
    }
}
