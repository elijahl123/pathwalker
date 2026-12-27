package pathwalker;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.world.InteractionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pathwalker.chatgpt.Account;
import pathwalker.chatgpt.Endpoints;

public final class PathwalkerClient implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("pathwalker");

    static Config config;
    static Walker walker;
    static Waypoints waypoints;
    static Stock stock;
    static Procedure procedure;
    static final Exposer exposer = new Exposer();

    @Override
    public void onInitializeClient() {
        config = Config.load();
        waypoints = Waypoints.load();
        stock = new Stock(waypoints);
        walker = new Walker(config, waypoints);
        procedure = new Procedure(config, walker, waypoints, new Account(Account.FILE, Endpoints.OPENAI));
        PauseCommand pause = new PauseCommand(walker, procedure);
        ClientCommandRegistrationCallback.EVENT.register(
                (dispatcher, context) -> {
                    GotoCommand.register(dispatcher, config, walker, waypoints);
                    MineCommand.register(dispatcher, config, walker, waypoints);
                    CraftCommand.register(dispatcher, config, walker, waypoints);
                    BuildCommand.register(dispatcher, config, walker, waypoints);
                    HuntCommand.register(dispatcher, config, walker, waypoints);
                    FishCommand.register(dispatcher, config, walker, waypoints);
                    FarmCommand.register(dispatcher, config, walker, waypoints);
                    ChestCommands.register(dispatcher, config, walker, waypoints);
                    GuardCommand.register(dispatcher, config);
                    ExposeCommand.register(dispatcher, exposer);
                    ProcedureCommand.register(dispatcher, config, procedure);
                    WaypointCommand.register(dispatcher, walker, waypoints);
                    pause.register(dispatcher);
                });
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (level.isClientSide()) {
                stock.clicked(hit.getBlockPos());
            }
            return InteractionResult.PASS;
        });
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (overlay) {
                UseJob.said = message.getString();
            }
        });
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> safely("setting up Baritone", client, c -> Pilot.hush(), null));
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> stock.leave());
        // A mistake in any of these must not take the whole game down with it.
        ClientTickEvents.START_CLIENT_TICK.register(client -> safely("remembering chests", client, stock::tick, null));
        Deaths deaths = new Deaths(walker, waypoints);
        ClientTickEvents.START_CLIENT_TICK.register(client -> safely("the death waypoint", client, deaths::tick, null));
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            long begin = System.nanoTime();
            Lag.begin();
            safely("the task", client, walker::tick, () -> walker.abort(client));
            Lag.add(System.nanoTime() - begin);
        });
        ClientTickEvents.START_CLIENT_TICK.register(client -> safely("checking placed blocks", client, Refused::tick, null));
        ClientTickEvents.START_CLIENT_TICK.register(client -> safely("pausing", client, pause::tick, null));
        ClientTickEvents.START_CLIENT_TICK.register(client -> safely("the panel", client, c -> Status.tick(walker), null));
        Status.register(walker);
        ClientTickEvents.START_CLIENT_TICK.register(client -> safely("the procedure", client, procedure::tick, () -> {
            procedure.cancel();
            walker.abort(client);
        }));
        ClientTickEvents.START_CLIENT_TICK.register(client -> safely("lighting up blocks", client, exposer::tick, exposer::clear));
    }

    /** How often each part has gone wrong, so that one that does so in every tick doesn't fill the log and the chat. */
    private static final java.util.Map<String, Integer> TROUBLE = new java.util.HashMap<>();

    /**
     * Runs a part of the mod. When it throws, that is written down, whatever was going on is given up and the player
     * hears about it. The game goes on.
     *
     * @param recover what gets the part back into a state from which it can go on, or null
     */
    static void safely(String what, net.minecraft.client.Minecraft client, java.util.function.Consumer<net.minecraft.client.Minecraft> part, Runnable recover) {
        try {
            part.accept(client);
        } catch (RuntimeException | StackOverflowError e) {
            int times = TROUBLE.merge(what, 1, Integer::sum);
            if (times <= 3 || times % 1200 == 0) {
                LOGGER.error("Something went wrong with {} ({} times so far)", what, times, e);
            }
            if (recover != null) {
                try {
                    recover.run();
                } catch (RuntimeException | StackOverflowError second) {
                    LOGGER.error("Could not clean up after that", second);
                }
            }
            if ((times <= 3 || times % 1200 == 0) && client.player != null) {
                String cause = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
                client.player.sendSystemMessage(net.minecraft.network.chat.Component.literal("Pathwalker ran into a mistake of its own with " + what
                        + (recover != null ? " and stopped it. You have control." : ".") + " The log has the details (" + cause + ").")
                        .withStyle(net.minecraft.ChatFormatting.RED));
            }
        }
    }
}
