package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.fail;
import static pathwalker.GotoCommand.tell;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/** The /build command. */
final class BuildCommand {
    private final Config config;
    private final Walker walker;
    private final Waypoints waypoints;

    private BuildCommand(Config config, Walker walker, Waypoints waypoints) {
        this.config = config;
        this.walker = walker;
        this.waypoints = waypoints;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Config config, Walker walker,
                         Waypoints waypoints) {
        BuildCommand command = new BuildCommand(config, walker, waypoints);
        dispatcher.register(literal("build")
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(literal("starter_home").then(WaypointCommand.name(waypoints).executes(command::build))));
    }

    private int build(CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        LocalPlayer player = source.getPlayer();
        Waypoints.Waypoint waypoint = WaypointCommand.find(context, waypoints);
        if (waypoint == null) {
            return 0;
        }
        if (player.isSpectator() || player.isPassenger()) {
            return fail(source, "I can't build while you are spectating or riding something.");
        }
        if (!config.breaking || !player.mayBuild()) {
            return fail(source, config.breaking ? "You can't place blocks in this game mode."
                    : "Building needs breaking blocks, which is off. Turn it on with /goto set breaking true.");
        }
        if (player.level().dimension() != Level.OVERWORLD) {
            return fail(source, "I can only build in the Overworld.");
        }
        String name = StringArgument.getString(context, "name");
        BuildingJob job = new BuildingJob(walker, config, waypoints, Recipes.of(source.getClient()).planner(), name,
                waypoint, new House(new BlockPos(waypoint.x(), waypoint.y(), waypoint.z())));
        String problem = job.problem(player);
        if (problem != null) {
            return fail(source, problem);
        }
        walker.start(source.getClient(), job);
        return tell(source, "Building a starter home at " + name + ". Use /build stop to take back control.");
    }
}
