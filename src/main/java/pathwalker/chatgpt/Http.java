package pathwalker.chatgpt;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;

/** Sends requests. Never follows a redirect, so that nothing secret goes to another address. */
final class Http {
    private static final int MAX_BYTES = 4_000_000;
    static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    record Answer(int status, JsonObject body, String id) {
        /** The code that OpenAI gives for an error, in any of the forms it comes in, or an empty text. */
        String error() {
            return Http.error(body);
        }
    }

    private Http() { }

    static HttpRequest.Builder to(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60)).header("Accept", "application/json");
    }

    static Answer post(URI uri, Map<String, String> form) throws IOException, InterruptedException {
        return send(to(uri).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encode(form))).build());
    }

    static Answer send(HttpRequest request) throws IOException, InterruptedException {
        HttpResponse<InputStream> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
        return new Answer(response.statusCode(), object(response), id(response));
    }

    static String id(HttpResponse<?> response) {
        return response.headers().firstValue("x-request-id").orElse("none");
    }

    /** What was answered, or an empty object when that isn't one. */
    static JsonObject object(HttpResponse<InputStream> response) throws IOException {
        try (InputStream in = response.body()) {
            JsonElement json = JsonParser.parseString(new String(in.readNBytes(MAX_BYTES), StandardCharsets.UTF_8));
            return json.isJsonObject() ? json.getAsJsonObject() : new JsonObject();
        } catch (JsonParseException e) {
            return new JsonObject();
        }
    }

    static String error(JsonObject body) {
        JsonElement error = body.get("error");
        if (error == null || error.isJsonNull()) {
            return text(body, "code");
        }
        return error.isJsonObject() ? text(error.getAsJsonObject(), "code") : error.isJsonPrimitive() ? error.getAsString() : "";
    }

    /** A text in an object, or an empty one when it isn't there. */
    static String text(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    static String encode(Map<String, String> values) {
        return values.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).collect(Collectors.joining("&"));
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
