package pathwalker.chatgpt;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Sends requests to a model at OpenAI, paid for by the player's ChatGPT plan. */
public final class Assistant {
    private static final Logger LOGGER = LoggerFactory.getLogger("pathwalker");
    private static final int MAX_CHARS = 2_000_000;
    private static final int TRIES = 4;
    /** Parts of a request that it also works without. */
    private static final Set<String> OPTIONAL = Set.of("tool_choice", "parallel_tool_calls");

    /** @param id what a request has to call it */
    public record Model(String id, String name) { }

    /**
     * @param arguments what the model filled the form in with, or null when it only wrote something
     * @param text      what it wrote
     */
    public record Reply(JsonObject arguments, String text) { }

    private final Account account;
    private volatile List<Model> models = List.of();

    public Assistant(Account account) {
        this.account = account;
    }

    /** To be called after the account has changed. */
    public void reset() {
        models = List.of();
    }

    /** The models that this account may use, the one that OpenAI puts first at the beginning. */
    public List<Model> models() throws Trouble, InterruptedException {
        if (!models.isEmpty()) {
            return models;
        }
        for (boolean renew = false; ; renew = true) {
            Http.Answer answer;
            try {
                answer = Http.send(Http.to(URI.create(account.endpoints().api() + "/models"))
                        .header("Authorization", "Bearer " + account.token(renew)).build());
            } catch (IOException e) {
                throw new Trouble("I couldn't reach OpenAI: " + e, e);
            }
            if (answer.status() == 401 && !renew) {
                continue;
            }
            if (answer.status() != 200) {
                throw trouble(answer.status(), answer.error(), answer.id());
            }
            List<Model> found = new ArrayList<>();
            if (answer.body().get("models") instanceof JsonArray list) {
                for (JsonElement element : list) {
                    if (element instanceof JsonObject model && Http.text(model, "visibility").equals("list") && !Http.text(model, "slug").isEmpty()) {
                        String name = Http.text(model, "display_name");
                        found.add(new Model(Http.text(model, "slug"), name.isEmpty() ? Http.text(model, "slug") : name));
                    }
                }
            }
            if (found.isEmpty()) {
                throw new Trouble("OpenAI doesn't offer a model for your account.");
            }
            return models = List.copyOf(found);
        }
    }

    /**
     * Asks the model to fill in a form.
     *
     * @param model  which one, or an empty text for the first one that the account may use
     * @param rules  what it should do
     * @param input  what this is about
     * @param form   the name of the form
     * @param about  what the form is for
     * @param schema which fields it has, as a JSON schema
     */
    public Reply ask(String model, String rules, String input, String form, String about, JsonObject schema) throws Trouble, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("model", model.isEmpty() ? models().get(0).id() : model);
        body.addProperty("instructions", rules);
        body.addProperty("store", false);
        body.addProperty("stream", true);
        body.add("input", array(object("type", "message", "role", "user", "content",
                array(object("type", "input_text", "text", input)))));
        body.add("tools", array(object("type", "function", "name", form, "description", about, "strict", true, "parameters", schema)));
        body.add("tool_choice", object("type", "function", "name", form));
        body.addProperty("parallel_tool_calls", false);
        boolean renew = false;
        for (int attempt = 1; ; attempt++) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(account.endpoints().api() + "/responses"))
                    .timeout(Duration.ofMinutes(2)).header("Authorization", "Bearer " + account.token(renew))
                    .header("Content-Type", "application/json").header("Accept", "text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
            renew = false;
            try {
                HttpResponse<InputStream> response = Http.CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() == 200) {
                    try (InputStream in = response.body()) {
                        return read(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)), form, Http.id(response));
                    }
                }
                JsonObject answer = Http.object(response);
                String code = Http.error(answer);
                String part = answer.get("error") instanceof JsonObject error ? Http.text(error, "param") : "";
                if (attempt < TRIES && response.statusCode() == 401 && attempt == 1) {
                    renew = true;
                } else if (attempt < TRIES && response.statusCode() == 503) {
                    Thread.sleep(2000L * attempt);
                } else if (attempt < TRIES && response.statusCode() == 400 && OPTIONAL.contains(part) && body.has(part)) {
                    body.remove(part);
                } else {
                    throw trouble(response.statusCode(), code, Http.id(response));
                }
            } catch (IOException e) {
                throw new Trouble("I lost the connection to ChatGPT: " + e, e);
            }
        }
    }

    /** Reads the answer, which arrives piece by piece. Only what is marked as complete counts. */
    static Reply read(BufferedReader lines, String form, String id) throws IOException, Trouble {
        StringBuilder data = new StringBuilder(), text = new StringBuilder();
        String filled = null;
        int total = 0;
        for (String line = lines.readLine(); line != null; line = lines.readLine()) {
            total += line.length();
            if (total > MAX_CHARS) {
                break;
            }
            if (line.startsWith("data:")) {
                data.append(line.substring(5).strip()).append('\n');
                continue;
            }
            if (!line.isEmpty() || data.isEmpty()) {
                continue;
            }
            JsonObject event = parse(data.toString());
            data.setLength(0);
            switch (Http.text(event, "type")) {
                case "response.output_item.done" -> {
                    if (event.get("item") instanceof JsonObject item) {
                        filled = filled(item, form, filled);
                    }
                }
                case "response.output_text.delta", "response.refusal.delta" -> text.append(Http.text(event, "delta"));
                case "response.completed" -> {
                    if (filled == null && event.get("response") instanceof JsonObject response && response.get("output") instanceof JsonArray output) {
                        for (JsonElement item : output) {
                            filled = item.isJsonObject() ? filled(item.getAsJsonObject(), form, filled) : filled;
                        }
                    }
                    if (filled == null && text.isEmpty()) {
                        throw new Trouble("ChatGPT gave an empty answer. Try again.");
                    }
                    return new Reply(filled == null ? null : parse(filled), text.toString());
                }
                case "response.failed" -> throw trouble(200, event.get("response") instanceof JsonObject response ? Http.error(response) : "", id);
                case "error" -> throw trouble(200, Http.error(event), id);
                case "response.incomplete" -> throw new Trouble("ChatGPT didn't finish its answer. Try again.");
                default -> { }
            }
        }
        throw new Trouble("The answer from ChatGPT broke off. Try again.");
    }

    private static String filled(JsonObject item, String form, String before) {
        return Http.text(item, "type").equals("function_call") && Http.text(item, "name").equals(form) ? Http.text(item, "arguments") : before;
    }

    private static JsonObject parse(String json) throws Trouble {
        try {
            return JsonParser.parseString(json) instanceof JsonObject object ? object : new JsonObject();
        } catch (JsonParseException e) {
            throw new Trouble("I couldn't read the answer from ChatGPT. Try again.", e);
        }
    }

    private static Trouble trouble(int status, String code, String id) {
        LOGGER.warn("ChatGPT answered with {} {}, request {}", status, code, id);
        return new Trouble(switch (code) {
            case "subscription_sharing_usage_limit_exceeded" ->
                    "The ChatGPT usage that this app may have is used up for now. You can see and change it in ChatGPT under Settings > Usage.";
            case "subscription_sharing_user_not_eligible" -> "OpenAI doesn't allow using your ChatGPT plan in other apps. It takes Plus or Pro.";
            case "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable" ->
                    "OpenAI can't use your ChatGPT plan at the moment. Try again later.";
            default -> status == 401 ? "OpenAI didn't accept your sign-in (" + code + "). If that goes on, use /procedure signin."
                    : status == 429 ? "ChatGPT gets too many requests at the moment. Try again later."
                    : status == 503 ? "ChatGPT can't be used at the moment. Try again later."
                    : "ChatGPT turned the request down (" + (code.isEmpty() ? "error " + status : code) + ").";
        });
    }

    // Writing JSON

    private static JsonArray array(JsonElement... elements) {
        JsonArray array = new JsonArray();
        for (JsonElement element : elements) {
            array.add(element);
        }
        return array;
    }

    /** @param pairs names and values in turn */
    private static JsonObject object(Object... pairs) {
        JsonObject object = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) {
            switch (pairs[i + 1]) {
                case JsonElement element -> object.add((String) pairs[i], element);
                case Boolean yes -> object.addProperty((String) pairs[i], yes);
                default -> object.addProperty((String) pairs[i], pairs[i + 1].toString());
            }
        }
        return object;
    }
}
