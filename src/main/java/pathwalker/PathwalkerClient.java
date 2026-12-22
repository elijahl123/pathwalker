package pathwalker;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PathwalkerClient implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("pathwalker");

    static Config config;
    static Walker walker;

    @Override
    public void onInitializeClient() {
        config = Config.load();
        walker = new Walker(config);
        ClientCommandRegistrationCallback.EVENT.register(
                (dispatcher, context) -> GotoCommand.register(dispatcher, config, walker));
        ClientTickEvents.START_CLIENT_TICK.register(walker::tick);
    }
}
