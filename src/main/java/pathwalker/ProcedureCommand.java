package pathwalker;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static pathwalker.GotoCommand.fail;
import static pathwalker.GotoCommand.tell;

import com.mojang.blaze3d.Blaze3D;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import java.net.URI;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.StringArgument;
import pathwalker.chatgpt.Account;
import pathwalker.chatgpt.Assistant;
import pathwalker.chatgpt.Task;
import pathwalker.chatgpt.Trouble;

/** The /procedure command. */
final class ProcedureCommand {
    /** Opens an address in the player's browser. */
    static Consumer<URI> browser = Blaze3D::openUri;

    private final Config config;
    private final Procedure procedure;
    private Task<?> signingIn;

    private ProcedureCommand(Config config, Procedure procedure) {
        this.config = config;
        this.procedure = procedure;
    }

    static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, Config config, Procedure procedure) {
        ProcedureCommand command = new ProcedureCommand(config, procedure);
        dispatcher.register(literal("procedure")
                .executes(command::status)
                .then(literal("stop").executes(c -> GotoCommand.stop(c, PathwalkerClient.walker)))
                .then(literal("signin").executes(command::signIn))
                .then(literal("signout").executes(c -> command.signOut(c, false))
                        .then(literal("forget").executes(c -> command.signOut(c, true))))
                .then(literal("model").executes(command::models)
                        .then(argument("model", StringArgument.greedyString()).executes(command::choose)))
                .then(argument("request", StringArgument.greedyString()).executes(command::start)));
    }

    private int start(CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        LocalPlayer player = source.getPlayer();
        if (player.isSpectator() || Boating.isStuckIn(player)) {
            return fail(source, "I can't do anything while you are spectating or riding something. Get off or change the game mode first.");
        }
        Account account = procedure.account();
        if (!account.isSignedIn()) {
            return fail(source, "This takes your ChatGPT account. Use /procedure signin first, which opens ChatGPT in your browser.");
        }
        if (!account.isAllowed()) {
            return fail(source, "You are signed in, but Pathwalker may not use your ChatGPT plan. Use /procedure signin to allow it.");
        }
        if (procedure.isPaused()) {
            tell(source, "This takes the place of the paused procedure.");
        }
        procedure.start(source.getClient(), StringArgument.getString(context, "request").trim());
        return 1;
    }

    private int status(CommandContext<FabricClientCommandSource> context) {
        Account account = procedure.account();
        return tell(context.getSource(), procedure.active() ? procedure.status()
                : (account.isAllowed() ? "Using your ChatGPT plan." : account.isSignedIn() ? "You are signed in, but Pathwalker may not use your ChatGPT plan."
                : "You are not signed in to ChatGPT. Use /procedure signin.") + " Say what you want in plain words, such as /procedure get me a full set of iron armor");
    }

    private int signIn(CommandContext<FabricClientCommandSource> context) {
        Minecraft client = context.getSource().getClient();
        if (signingIn != null) {
            signingIn.cancel();
        }
        Account account = procedure.account();
        Assistant assistant = procedure.assistant();
        boolean first = !account.isSignedIn();
        signingIn = run(client, () -> {
            account.signIn(browser);
            assistant.reset();
            return account.isAllowed();
        }, allowed -> {
            if (!allowed) {
                Walker.say(client, "You are signed in, but didn't allow Pathwalker to use your ChatGPT plan, which /procedure needs. "
                        + "Use /procedure signin again to allow it.", ChatFormatting.YELLOW);
                return;
            }
            Walker.say(client, "You are signed in to ChatGPT.", ChatFormatting.GREEN);
            if (first) {
                Walker.say(client, "You're using your ChatGPT plan: every /procedure counts towards its usage. "
                        + "You can see and limit that in ChatGPT under Settings > Usage.");
            }
        });
        return tell(context.getSource(), "Opening ChatGPT in your browser. Sign in there, allow Pathwalker to use your plan, and come back.");
    }

    private int signOut(CommandContext<FabricClientCommandSource> context, boolean forget) {
        Minecraft client = context.getSource().getClient();
        procedure.cancel();
        Account account = procedure.account();
        Assistant assistant = procedure.assistant();
        run(client, () -> {
            assistant.reset();
            return account.signOut(forget);
        }, confirmed -> Walker.say(client, "You are signed out of ChatGPT." + (confirmed ? ""
                : " OpenAI didn't confirm it, so also disconnect Pathwalker in ChatGPT under Settings > Security and login.")));
        return 1;
    }

    private int models(CommandContext<FabricClientCommandSource> context) {
        Minecraft client = context.getSource().getClient();
        Assistant assistant = procedure.assistant();
        run(client, assistant::models, models -> Walker.say(client, "Using " + (config.model.isEmpty() ? models.get(0).id() + ", the first one" : config.model)
                + ". You can choose from: " + names(models) + ". Change it with /procedure model <name>, or /procedure model default."));
        return 1;
    }

    private int choose(CommandContext<FabricClientCommandSource> context) {
        Minecraft client = context.getSource().getClient();
        String name = StringArgument.getString(context, "model").trim();
        if (name.equals("default")) {
            config.model = "";
            config.save();
            return tell(context.getSource(), "Using the model that OpenAI puts first.");
        }
        Assistant assistant = procedure.assistant();
        run(client, () -> {
            try {
                return assistant.models();
            } catch (Trouble e) {
                return List.<Assistant.Model>of();
            }
        }, models -> {
            if (!models.isEmpty() && models.stream().noneMatch(m -> m.id().equals(name))) {
                Walker.say(client, "Your account has no model called " + name + ". You can choose from: " + names(models) + ".", ChatFormatting.RED);
                return;
            }
            config.model = name;
            config.save();
            Walker.say(client, "Using " + name + " from now on." + (models.isEmpty() ? " I couldn't check whether your account has it." : ""));
        });
        return 1;
    }

    private static String names(List<Assistant.Model> models) {
        return models.stream().map(Assistant.Model::id).collect(Collectors.joining(", "));
    }

    /** Does something in the background, and then goes on in the game or tells the player what went wrong. */
    private static <T> Task<T> run(Minecraft client, Callable<T> work, Consumer<T> next) {
        Task<T> task = Task.start(work);
        task.then(() -> client.execute(() -> {
            try {
                next.accept(task.get());
            } catch (Trouble e) {
                Walker.say(client, e.getMessage(), ChatFormatting.RED);
            }
        }));
        return task;
    }
}
