package pathwalker;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import pathwalker.chatgpt.Account;
import pathwalker.chatgpt.Assistant;
import pathwalker.chatgpt.Task;
import pathwalker.chatgpt.Trouble;

/**
 * Something the player asked for in plain words. ChatGPT turns it into steps, which are then done one after another, and
 * hears about it when one of them doesn't work out.
 */
final class Procedure {
    /** How often to ask ChatGPT for one request, since every time counts towards the player's usage. */
    private static final int MAX_QUESTIONS = 6;
    private static final int MAX_STEPS = 30;
    private static final int MAX_MESSAGE = 400;
    private static final int PATIENCE_TICKS = 20 * 180;
    /** Lets what the last step did arrive. */
    private static final int PAUSE_TICKS = 5;

    private enum State { IDLE, ASKING, PAUSING, WORKING }

    private final Config config;
    private final Walker walker;
    private final Waypoints waypoints;
    private Account account;
    private Assistant assistant;

    private State state = State.IDLE;
    private String request;
    private ClientLevel level;
    private Task<Assistant.Reply> question;
    private int questions;
    private int waited;
    private List<Step> steps = List.of();
    private int index;
    private final List<String> finished = new ArrayList<>();
    /** What didn't work, so that it isn't tried in the same way forever. */
    private final Set<String> failures = new HashSet<>();
    /** The journey or job that belongs to this. Any other means that the player has started something else. */
    private int run;

    Procedure(Config config, Walker walker, Waypoints waypoints, Account account) {
        this.config = config;
        this.walker = walker;
        this.waypoints = waypoints;
        use(account);
    }

    /** Changes to another account, which the tests need. */
    void use(Account next) {
        account = next;
        assistant = new Assistant(next);
    }

    Account account() {
        return account;
    }

    Assistant assistant() {
        return assistant;
    }

    boolean active() {
        return state != State.IDLE;
    }

    /** Whether the player has put it off for a while. */
    boolean isPaused() {
        return active() && walker.isPaused(run);
    }

    /** Whether nothing else has been put off after it. */
    boolean isPausedLast() {
        return isPaused() && walker.isLastPaused(run);
    }

    /** Puts it off while no step is being done. */
    void putOff(Minecraft client) {
        walker.putOff(client, "the procedure");
    }

    /** What it is doing, for the player. */
    String status() {
        return (isPaused() ? "Paused. " : "") + switch (state) {
            case IDLE -> "No procedure is going on.";
            case ASKING -> "Waiting for ChatGPT: " + request;
            default -> "Step " + Math.min(index + 1, steps.size()) + " of " + steps.size() + ": " + steps.get(Math.min(index, steps.size() - 1));
        };
    }

    void start(Minecraft client, String text) {
        cancel();
        request = text;
        level = client.level;
        questions = 0;
        run = walker.runs();
        finished.clear();
        failures.clear();
        steps = List.of();
        index = 0;
        ask(client, null);
    }

    /** Forgets it without a word. False when there was none. */
    boolean cancel() {
        if (question != null) {
            question.cancel();
            question = null;
        }
        boolean was = active();
        state = State.IDLE;
        if (was) {
            walker.dropPaused(run);
        }
        return was;
    }

    private void end(Minecraft client, String message, ChatFormatting color) {
        cancel();
        Walker.say(client, message, color);
        walker.remind(client);
    }

    void tick(Minecraft client) {
        if (state == State.IDLE) {
            return;
        }
        LocalPlayer player = client.player;
        if (player == null || client.level == null) {
            cancel();
            return;
        }
        if (player.isAlive() && isPaused()) {
            // The player may even be in another dimension.
            level = null;
            return;
        }
        if (level == null) {
            level = client.level;
        }
        if (!player.isAlive() || client.level != level) {
            end(client, player.isAlive() ? "The procedure ended because you are somewhere else now." : "The procedure ended because you died.",
                    ChatFormatting.YELLOW);
            return;
        }
        if (walker.runs() != run) {
            end(client, "The procedure ended because you started something else.", ChatFormatting.YELLOW);
            return;
        }
        switch (state) {
            case ASKING -> listen(client, player);
            case PAUSING -> {
                if (!client.isPaused() && ++waited > PAUSE_TICKS) {
                    begin(client, player);
                }
            }
            case WORKING -> {
                if (!walker.active()) {
                    Walker.Outcome outcome = walker.outcome();
                    if (outcome == null || outcome.run() != run || outcome.handed()) {
                        end(client, "The procedure ended. To go on, ask for it again.", ChatFormatting.YELLOW);
                    } else {
                        ended(client, outcome.done(), outcome.message());
                    }
                }
            }
            default -> { }
        }
    }

    // Asking

    /** @param news what has happened since the last time, or null at the beginning */
    private void ask(Minecraft client, JsonObject news) {
        if (questions++ >= MAX_QUESTIONS) {
            end(client, "I have asked ChatGPT " + MAX_QUESTIONS + " times and am still not done, so I stop here.", ChatFormatting.YELLOW);
            return;
        }
        JsonObject input = new JsonObject();
        input.addProperty("request", request);
        if (news != null) {
            JsonArray done = new JsonArray();
            finished.forEach(done::add);
            input.add("steps_done", done);
            news.entrySet().forEach(e -> input.add(e.getKey(), e.getValue()));
            input.addProperty("task", "Give the steps that are still needed from here on. If nothing is left to do, or it can't be done, "
                    + "give no steps and tell the player in message.");
        }
        input.add("situation", Briefing.situation(client, client.player, waypoints, PathwalkerClient.stock));
        String text = input.toString(), model = config.model;
        Assistant asked = assistant;
        question = Task.start(() -> asked.ask(model, Briefing.RULES, text, Briefing.FORM, Briefing.ABOUT, Briefing.schema()));
        state = State.ASKING;
        waited = 0;
        Walker.say(client, news == null ? "Asking ChatGPT. Use /procedure stop to call it off." : "Asking ChatGPT how to go on.", ChatFormatting.GRAY);
    }

    private void listen(Minecraft client, LocalPlayer player) {
        if (!question.isDone()) {
            if (++waited > PATIENCE_TICKS) {
                end(client, "ChatGPT takes too long to answer. Try again.", ChatFormatting.RED);
            }
            return;
        }
        Assistant.Reply reply;
        try {
            reply = question.get();
        } catch (Trouble e) {
            end(client, e.getMessage(), ChatFormatting.RED);
            return;
        } finally {
            question = null;
        }
        JsonObject answer = reply.arguments();
        String message = answer == null ? reply.text() : answer.get("message") instanceof JsonElement m && m.isJsonPrimitive() ? m.getAsString() : "";
        message = message.replace('\u00a7', ' ').replaceAll("\\p{C}", " ").trim();
        if (!message.isEmpty()) {
            Walker.say(client, "ChatGPT: " + (message.length() > MAX_MESSAGE ? message.substring(0, MAX_MESSAGE) + "..." : message), ChatFormatting.AQUA);
        }
        List<Step> next = new ArrayList<>();
        try {
            if (answer != null && answer.get("steps") instanceof JsonArray list) {
                for (JsonElement step : list) {
                    next.add(Step.read(step, client, waypoints));
                }
            }
            if (next.size() > MAX_STEPS) {
                throw new Step.Invalid("There are more than " + MAX_STEPS + " steps.");
            }
            if (next.stream().limit(Math.max(0, next.size() - 1)).anyMatch(s -> s.action() == Step.Action.DECIDE_NEXT)) {
                throw new Step.Invalid("decide_next is not the last step.");
            }
        } catch (Step.Invalid e) {
            PathwalkerClient.LOGGER.info("ChatGPT gave steps that can't be used: {} {}", e.getMessage(), answer);
            if (!failures.add(e.getMessage())) {
                end(client, "ChatGPT keeps giving steps that I can't use. " + e.getMessage(), ChatFormatting.RED);
                return;
            }
            JsonObject news = new JsonObject();
            news.addProperty("your_last_steps_were_not_used_because", e.getMessage());
            news.add("your_last_steps", answer.get("steps"));
            ask(client, news);
            return;
        }
        PathwalkerClient.LOGGER.info("Steps from ChatGPT for \"{}\": {}", request, next);
        if (next.isEmpty()) {
            end(client, finished.isEmpty() ? "There is nothing for me to do." : "The procedure is finished.",
                    finished.isEmpty() ? ChatFormatting.YELLOW : ChatFormatting.GREEN);
            return;
        }
        steps = List.copyOf(next);
        index = 0;
        for (int i = 0; i < steps.size(); i++) {
            Walker.say(client, i + 1 + ". " + steps.get(i), ChatFormatting.GRAY);
        }
        Walker.say(client, "Use /procedure stop to take back control.", ChatFormatting.GRAY);
        pause();
    }

    // Working

    private void pause() {
        state = State.PAUSING;
        waited = 0;
    }

    private void begin(Minecraft client, LocalPlayer player) {
        if (index >= steps.size()) {
            end(client, "The procedure is finished.", ChatFormatting.GREEN);
            return;
        }
        Step step = steps.get(index);
        if (step.action() == Step.Action.DECIDE_NEXT) {
            ask(client, new JsonObject());
            return;
        }
        Walker.say(client, "Step " + (index + 1) + " of " + steps.size() + ": " + step + ".", ChatFormatting.AQUA);
        int count = 0;
        if (step.action() == Step.Action.TAKE || step.action() == Step.Action.MINE || step.action() == Step.Action.CRAFT) {
            count = step.wanted(player);
            if (step.action() != Step.Action.MINE) {
                count -= player.getInventory().countItem(step.item());
            }
            if (count <= 0) {
                ended(client, true, "Not needed, you have enough.");
                return;
            }
        }
        if (step.action() == Step.Action.CHECK_CHESTS || step.action() == Step.Action.TAKE) {
            fetch(client, step, count);
            return;
        }
        Job job = step.job(client, walker, config, waypoints, index == steps.size() - 1);
        if (job != null) {
            state = State.WORKING;
            walker.start(client, job);
            run = walker.runs();
        } else {
            execute(client, player, step.command(count));
        }
    }

    private void fetch(Minecraft client, Step step, int count) {
        String name = step.waypoint();
        Waypoints.Waypoint waypoint = waypoints.here(client).get(name);
        if (waypoint == null || !waypoint.isProtecting()) {
            ended(client, false, "The waypoint " + name + " or its protected area is gone.");
            return;
        }
        boolean take = step.action() == Step.Action.TAKE;
        state = State.WORKING;
        walker.start(client, new FetchJob(walker, name, waypoint, take ? step.item() : null, count));
        run = walker.runs();
    }

    /** Gives one of the mod's own commands, just as the player would. */
    private void execute(Minecraft client, LocalPlayer player, String command) {
        state = State.WORKING;
        GotoCommand.problem = "";
        boolean counts = config.countItems;
        int result;
        try {
            // The steps say how many to have, whatever /mine is set to.
            config.countItems = true;
            result = ClientCommands.getActiveDispatcher().execute(command,
                    (FabricClientCommandSource) player.connection.getSuggestionsProvider());
        } catch (CommandSyntaxException e) {
            GotoCommand.problem = e.getMessage();
            Walker.say(client, e.getMessage(), ChatFormatting.RED);
            result = 0;
        } finally {
            config.countItems = counts;
        }
        if (walker.runs() == run) {
            // It has only said something, such as that there is enough already.
            ended(client, result > 0, result > 0 ? "Not needed." : GotoCommand.problem);
        }
        run = walker.runs();
    }

    private void ended(Minecraft client, boolean worked, String message) {
        Step step = steps.get(index);
        if (worked) {
            finished.add(step + ": " + message);
            index++;
            pause();
            return;
        }
        if (!failures.add(step + message)) {
            end(client, "That didn't work the second time either, so the procedure ends here.", ChatFormatting.YELLOW);
            return;
        }
        JsonObject news = new JsonObject();
        news.addProperty("step_that_failed", step.toString());
        news.addProperty("reason", message);
        JsonArray left = new JsonArray();
        steps.stream().skip(index + 1).forEach(s -> left.add(s.toString()));
        news.add("steps_not_done_yet", left);
        ask(client, news);
    }
}
