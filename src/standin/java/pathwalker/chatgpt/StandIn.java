package pathwalker.chatgpt;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Stands in for OpenAI in the tests, on this computer only. Behaves the way OpenAI's documentation describes, and is as
 * strict about what it gets.
 */
public final class StandIn implements AutoCloseable {
    public static final String CLIENT = "oaiapp_test";
    private static final String ALL = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct";

    private final HttpServer server;
    private final KeyPair keys;
    private final Map<String, String> authorized = new HashMap<>();
    /** What to answer to the next requests: a form that is filled in, or a status and an error code such as "503 code". */
    public final Deque<String> answers = new ArrayDeque<>();
    /** The requests to the model so far. */
    public final List<JsonObject> requests = new ArrayList<>();
    /** What was wrong with something that was sent. */
    public final List<String> complaints = new ArrayList<>();
    public final List<Map<String, String>> tokenRequests = new ArrayList<>();
    public Map<String, String> lastSignIn = Map.of();
    public String subject = "account-1";
    public String scopes = ALL;
    public String audience = CLIENT;
    public String signInError;
    public String refreshError;
    public boolean forge;
    public long lifetime = 3600;
    public boolean revoked;
    public String refresh = "";
    public String access = "";
    private int issued;

    public StandIn() throws IOException, GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), 0);
        server.createContext("/token", this::token);
        server.createContext("/keys", e -> json(e, 200, keys()));
        server.createContext("/discovery", e -> json(e, 200, "{\"revocation_endpoint\":\"" + address() + "/revoke\"}"));
        server.createContext("/revoke", this::revoke);
        server.createContext("/v1/models", this::models);
        server.createContext("/v1/responses", this::respond);
        server.start();
    }

    public String address() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public Endpoints endpoints() {
        String base = address();
        return new Endpoints(base, URI.create(base + "/authorize"), URI.create(base + "/token"), URI.create(base + "/keys"),
                URI.create(base + "/discovery"), base + "/v1");
    }

    @Override
    public void close() {
        server.stop(0);
    }

    // The player in the browser

    /** Signs in and allows everything, the way a browser would. */
    public void browse(URI address) {
        Thread.ofPlatform().daemon().start(() -> answer(address));
    }

    private void answer(URI address) {
        Map<String, String> query = Callback.values(address.getRawQuery());
        lastSignIn = query;
        boolean isNew = query.get("client_id").equals("dynamic_agent_client");
        expect(isNew == query.containsKey("agent_name_hint"), "agent_name_hint");
        expect(query.getOrDefault("ext_agent_host_id", "").startsWith("urn:uuid:"), "ext_agent_host_id");
        expect(query.getOrDefault("redirect_uri", "").matches("http://127\\.0\\.0\\.1:\\d+/auth/callback"), "redirect_uri");
        expect(ALL.equals(query.get("scope")), "scope");
        expect("S256".equals(query.get("code_challenge_method")), "code_challenge_method");
        String code = "code-" + ++issued;
        authorized.put(code, query.get("code_challenge") + " " + query.get("redirect_uri") + " " + query.get("nonce"));
        // Somebody else who tries to get in first.
        get(query.get("redirect_uri") + "?code=stolen&state=guess&client_id=" + CLIENT);
        get(query.get("redirect_uri") + "?" + Http.encode(signInError != null ? Map.of("error", signInError, "state", query.get("state"))
                : Map.of("code", code, "state", query.get("state"), "client_id", CLIENT, "scope", scopes)));
    }

    private static void get(String address) {
        try {
            HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(address)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    // OpenAI

    private void expect(boolean right, String what) {
        if (!right) {
            complaints.add(what);
        }
    }

    private void token(HttpExchange exchange) throws IOException {
        Map<String, String> form = Callback.values(body(exchange));
        tokenRequests.add(form);
        expect(CLIENT.equals(form.get("client_id")), "client_id of a token request");
        expect((address() + "/v1").equals(form.get("resource")), "resource of a token request");
        String nonce = "";
        if ("authorization_code".equals(form.get("grant_type"))) {
            String[] known = authorized.getOrDefault(form.get("code"), "none none none").split(" ");
            authorized.remove(form.get("code"));
            if (!known[0].equals(Account.challenge(form.getOrDefault("code_verifier", ""))) || !known[1].equals(form.get("redirect_uri"))) {
                json(exchange, 400, "{\"error\":\"invalid_grant\"}");
                return;
            }
            nonce = known[2];
        } else if (refreshError != null) {
            json(exchange, refreshError.startsWith("invalid") ? 400 : 503, "{\"error\":\"" + refreshError + "\"}");
            return;
        } else if (!refresh.equals(form.get("refresh_token"))) {
            json(exchange, 400, "{\"error\":{\"code\":\"refresh_token_reused\"}}");
            return;
        }
        access = "access-" + ++issued;
        refresh = "refresh-" + issued;
        json(exchange, 200, "{\"token_type\":\"Bearer\",\"access_token\":\"" + access + "\",\"refresh_token\":\"" + refresh + "\",\"expires_in\":"
                + lifetime + ",\"scope\":\"" + scopes + "\",\"id_token\":\"" + idToken(nonce) + "\"}");
    }

    private String idToken(String nonce) {
        long now = System.currentTimeMillis() / 1000;
        String text = encode("{\"alg\":\"RS256\",\"kid\":\"one\"}") + "." + encode("{\"iss\":\"" + address() + "\",\"aud\":\"" + audience
                + "\",\"sub\":\"" + subject + "\",\"nonce\":\"" + nonce + "\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}");
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(keys.getPrivate());
            signature.update((forge ? text + "x" : text).getBytes(StandardCharsets.US_ASCII));
            return text + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private String keys() {
        RSAPublicKey key = (RSAPublicKey) keys.getPublic();
        return "{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"one\",\"n\":\"" + encode(key.getModulus()) + "\",\"e\":\"" + encode(key.getPublicExponent()) + "\"}]}";
    }

    private void revoke(HttpExchange exchange) throws IOException {
        Map<String, String> form = Callback.values(body(exchange));
        revoked = refresh.equals(form.get("token")) && "refresh_token".equals(form.get("token_type_hint")) && CLIENT.equals(form.get("client_id"));
        json(exchange, 200, "");
    }

    private boolean isAllowed(HttpExchange exchange) throws IOException {
        if (("Bearer " + access).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            return true;
        }
        json(exchange, 401, "{\"error\":{\"code\":\"subscription_sharing_invalid_user\"}}");
        return false;
    }

    private void models(HttpExchange exchange) throws IOException {
        if (isAllowed(exchange)) {
            json(exchange, 200, "{\"models\":[{\"slug\":\"hidden\",\"visibility\":\"hide\"},{\"slug\":\"model-a\",\"visibility\":\"list\",\"display_name\":\"A\"},"
                    + "{\"slug\":\"model-b\",\"visibility\":\"list\"}]}");
        }
    }

    private void respond(HttpExchange exchange) throws IOException {
        JsonObject request = JsonParser.parseString(body(exchange)).getAsJsonObject();
        if (!isAllowed(exchange)) {
            return;
        }
        expect(!request.get("store").getAsBoolean() && request.get("stream").getAsBoolean(), "store and stream");
        for (String no : List.of("temperature", "max_output_tokens", "metadata", "user", "previous_response_id", "truncation")) {
            expect(!request.has(no), no);
        }
        requests.add(request);
        String answer = answers.isEmpty() ? "500 nothing_prepared" : answers.poll();
        if (answer.matches("\\d{3} .*")) {
            String[] parts = answer.split(" ");
            json(exchange, Integer.parseInt(parts[0]), "{\"error\":{\"code\":\"" + parts[1] + "\",\"param\":" + (parts.length > 2 ? "\"" + parts[2] + "\"" : "null") + "}}");
            return;
        }
        List<String> events = new ArrayList<>();
        events.add("{\"type\":\"response.created\"}");
        if (answer.startsWith("text ")) {
            events.add(event("response.output_text.delta", "delta", answer.substring(5)));
        } else if (!answer.startsWith("broken") && !answer.startsWith("failed ")) {
            JsonObject item = new JsonObject();
            item.addProperty("type", "function_call");
            item.addProperty("call_id", "call-1");
            item.addProperty("name", request.getAsJsonArray("tools").get(0).getAsJsonObject().get("name").getAsString());
            item.addProperty("arguments", answer);
            JsonObject done = new JsonObject();
            done.addProperty("type", "response.output_item.done");
            done.add("item", item);
            events.add(done.toString());
        }
        if (answer.startsWith("failed ")) {
            events.add("{\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"" + answer.substring(7) + "\"}}}");
        } else if (!answer.startsWith("broken")) {
            JsonObject response = new JsonObject();
            response.add("output", new JsonArray());
            JsonObject completed = new JsonObject();
            completed.addProperty("type", "response.completed");
            completed.add("response", response);
            events.add(completed.toString());
        }
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        for (String event : events) {
            exchange.getResponseBody().write(("event: any\ndata: " + event + "\n\n").getBytes(StandardCharsets.UTF_8));
            exchange.getResponseBody().flush();
        }
        exchange.close();
    }

    private static String event(String type, String name, String value) {
        JsonObject event = new JsonObject();
        event.addProperty("type", type);
        event.addProperty(name, value);
        return event.toString();
    }

    private static String body(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void json(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static String encode(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(BigInteger number) {
        byte[] bytes = number.toByteArray();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes[0] == 0 ? java.util.Arrays.copyOfRange(bytes, 1, bytes.length) : bytes);
    }
}
