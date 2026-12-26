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
                    ChestCommands.register(dispatcher, walker, waypoints);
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
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> stock.leave());
        ClientTickEvents.START_CLIENT_TICK.register(stock::tick);
        ClientTickEvents.START_CLIENT_TICK.register(new Deaths(walker, waypoints)::tick);
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            long begin = System.nanoTime();
            Lag.begin();
            walker.tick(client);
            Lag.add(System.nanoTime() - begin);
        });
        ClientTickEvents.START_CLIENT_TICK.register(pause::tick);
        ClientTickEvents.START_CLIENT_TICK.register(client -> Status.tick(walker));
        Status.register(walker);
        ClientTickEvents.START_CLIENT_TICK.register(procedure::tick);
        ClientTickEvents.START_CLIENT_TICK.register(exposer::tick);
    }
}
