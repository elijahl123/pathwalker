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

/** The /fish command. */
final class FishCommand {
    private final Config config;
    private final Walker walker;
    private final Waypoints waypoints;

    private FishCommand(Config config, Walker walker, Waypoints waypoints) {
        this.config = config;
        this.walker = walker;
        this.waypoints = waypoints;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Config config, Walker walker,
                         Waypoints waypoints) {
        FishCommand command = new FishCommand(config, walker, waypoints);
        dispatcher.register(literal("fish")
                .executes(c -> command.fish(c, 0, null, null))
                .then(literal("stop").executes(c -> GotoCommand.stop(c, walker)))
                .then(literal("return").then(WaypointCommand.name(waypoints).executes(c -> command.fishAndReturn(c, 0))))
                .then(argument("amount", IntegerArgument.integer(1))
                        .executes(c -> command.fish(c, IntegerArgument.getInteger(c, "amount"), null, null))
                        .then(literal("return").then(WaypointCommand.name(waypoints)
                                .executes(c -> command.fishAndReturn(c, IntegerArgument.getInteger(c, "amount")))))));
    }

    private int fishAndReturn(CommandContext<FabricClientCommandSource> context, int amount) {
        Waypoints.Waypoint waypoint = WaypointCommand.find(context, waypoints);
        return waypoint == null ? 0 : fish(context, amount, StringArgument.getString(context, "name"), waypoint);
    }

    /** @param amount how many things to catch, or 0 for no limit */
    private int fish(CommandContext<FabricClientCommandSource> context, int amount, String home, Waypoints.Waypoint waypoint) {
        FabricClientCommandSource source = context.getSource();
        LocalPlayer player = source.getPlayer();
        if (player.isSpectator() || Boating.isStuckIn(player)) {
            return fail(source, "I can't fish while you are spectating or riding something. Get off or change the game mode first.");
        }
        if (FishingJob.rod(player) < 0) {
            return fail(source, "I need a fishing rod. Get one with /craft fishing_rod.");
        }
        walker.start(source.getClient(), new FishingJob(walker, config, waypoints, amount,
                waypoint == null ? null : waypoint.target(home)));
        return tell(source, "Fishing" + (amount == 0 ? "" : " for " + amount + (amount == 1 ? " thing" : " things"))
                + (home == null ? "" : ", then returning to " + home) + ". Use /fish stop to take back control.");
    }
}
