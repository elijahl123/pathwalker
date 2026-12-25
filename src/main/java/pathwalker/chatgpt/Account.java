package pathwalker.chatgpt;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The player's ChatGPT account, which the player signs in to in the browser. Follows "Sign in with ChatGPT" for open-source
 * apps: https://developers.openai.com/siwc/token-sharing-open-source
 *
 * <p>What it takes to use the account is kept in the player's home folder instead of the game's, so that it doesn't get
 * shared along with a world, a mod pack or a repository.
 */
public final class Account {
    public static final Path FILE = Path.of(System.getProperty("user.home"), ".config", "pathwalker", "chatgpt.json");

    private static final Logger LOGGER = LoggerFactory.getLogger("pathwalker");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String NAME = "Pathwalker";
    /** Stands for an app that has no id yet and gets one by signing in. */
    private static final String NEW_CLIENT = "dynamic_agent_client";
    private static final String USE_PLAN = "chatgpt.tokens.use.direct";
    private static final String SCOPES = "openid profile email offline_access resource.invoke " + USE_PLAN;
    private static final Duration PATIENCE = Duration.ofMinutes(5);
    private static final long EARLY_MILLIS = 120_000;
    /** Reasons for which only signing in again helps. */
    private static final Set<String> OVER = Set.of("invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired",
            "refresh_token_invalidated", "refresh_token_reused");

    /**
     * @param host      a random name for this computer, which OpenAI asks for
     * @param client    the id this app got for this player
     * @param subject   which account that is for
     * @param allowed   whether the player lets the app use the plan
     * @param expiresAt until when the access token works
     */
    private record Saved(String host, String client, String subject, String access, String refresh, long expiresAt, boolean allowed) {
        private Saved withoutTokens() {
            return new Saved(host, client, subject, null, null, 0, false);
        }

        private boolean isSignedIn() {
            return client != null && access != null && refresh != null;
        }
    }

    private final Path file;
    private final Endpoints endpoints;
    private volatile Saved saved;

    public Account(Path file, Endpoints endpoints) {
        this.file = file;
        this.endpoints = endpoints;
        this.saved = load();
    }

    public boolean isSignedIn() {
        return saved.isSignedIn();
    }

    /** Whether the player lets the app use the ChatGPT plan. */
    public boolean isAllowed() {
        return saved.isSignedIn() && saved.allowed;
    }

    Endpoints endpoints() {
        return endpoints;
    }

    // Signing in

    /**
     * Has the player sign in, which can take minutes.
     *
     * @param browser opens an address in the player's browser
     */
    public void signIn(Consumer<URI> browser) throws Trouble, InterruptedException {
        Saved before = saved;
        if (before.host == null) {
            before = new Saved("urn:uuid:" + UUID.randomUUID(), null, null, null, null, 0, false);
            save(before);
        }
        boolean isNew = before.client == null;
        String state = random(), nonce = random(), verifier = random();
        try (Callback callback = Callback.open()) {
            Map<String, String> query = new LinkedHashMap<>();
            query.put("client_id", isNew ? NEW_CLIENT : before.client);
            if (isNew) {
                query.put("agent_name_hint", NAME);
            }
            query.put("ext_agent_host_id", before.host);
            query.put("response_type", "code");
            query.put("redirect_uri", callback.address());
            query.put("scope", SCOPES);
            query.put("resource", endpoints.api());
            query.put("state", state);
            query.put("nonce", nonce);
            query.put("code_challenge_method", "S256");
            query.put("code_challenge", challenge(verifier));
            if (before.isSignedIn() && !before.allowed) {
                // Otherwise ChatGPT remembers that the player said no and doesn't ask again.
                query.put("prompt", "consent");
            }
            browser.accept(URI.create(endpoints.authorize() + "?" + Http.encode(query)));
            Map<String, String> answer = callback.await(state, PATIENCE);
            if (answer.containsKey("error")) {
                LOGGER.warn("Signing in to ChatGPT failed: {}", answer.get("error"));
                throw new Trouble(answer.get("error").equals("access_denied") ? "You didn't allow it, so you are not signed in."
                        : "ChatGPT didn't let you sign in (" + answer.get("error") + ").");
            }
            String client = answer.getOrDefault("client_id", isNew ? "" : before.client);
            if (client.isEmpty() || client.equals(NEW_CLIENT) || !isNew && !client.equals(before.client) || !answer.containsKey("code")) {
                throw new Trouble("The answer from signing in is not complete. Try again with /procedure signin.");
            }
            if (isNew) {
                // Should anything go wrong from here on, the next try is for the same app.
                before = new Saved(before.host, client, null, null, null, 0, false);
                save(before);
            }
            exchange(before, client, answer, callback.address(), verifier, nonce);
        } catch (IOException e) {
            throw new Trouble("I couldn't reach OpenAI to sign in: " + e, e);
        }
    }

    private void exchange(Saved before, String client, Map<String, String> answer, String address, String verifier, String nonce)
            throws Trouble, IOException, InterruptedException {
        Http.Answer tokens = Http.post(endpoints.token(), Map.of("grant_type", "authorization_code", "client_id", client,
                "code", answer.get("code"), "code_verifier", verifier, "redirect_uri", address, "resource", endpoints.api()));
        if (tokens.status() != 200) {
            LOGGER.warn("Signing in to ChatGPT failed with {} {}, request {}", tokens.status(), tokens.error(), tokens.id());
            throw new Trouble("ChatGPT didn't let you sign in (" + tokens.status() + " " + tokens.error() + "). Try again with /procedure signin.");
        }
        Http.Answer keys = Http.send(Http.to(endpoints.keys()).build());
        String subject = IdToken.subject(Http.text(tokens.body(), "id_token"), keys.body(), endpoints.issuer(), client, nonce,
                System.currentTimeMillis() / 1000);
        if (before.subject != null && !before.subject.equals(subject)) {
            throw new Trouble("That is another ChatGPT account than before. To change to it, use /procedure signout forget and sign in again.");
        }
        String scopes = tokens.body().has("scope") ? Http.text(tokens.body(), "scope") : answer.getOrDefault("scope", "");
        store(new Saved(before.host, client, subject, null, null, 0, Arrays.asList(scopes.split(" ")).contains(USE_PLAN)), tokens.body());
    }

    /** Keeps new tokens. Each refresh token works only once, so the new one has to replace it. */
    private synchronized void store(Saved base, JsonObject tokens) throws Trouble {
        String access = Http.text(tokens, "access_token");
        String refresh = tokens.has("refresh_token") ? Http.text(tokens, "refresh_token") : base.refresh;
        if (access.isEmpty() || refresh == null || refresh.isEmpty()) {
            throw new Trouble("The answer from signing in is not complete. Try again with /procedure signin.");
        }
        long seconds = tokens.has("expires_in") ? tokens.get("expires_in").getAsLong() : 3600;
        save(new Saved(base.host, base.client, base.subject, access, refresh, System.currentTimeMillis() + seconds * 1000, base.allowed));
    }

    // Using it

    /**
     * What to show OpenAI with a request.
     *
     * @param renew whether the last one was turned down
     */
    synchronized String token(boolean renew) throws Trouble, InterruptedException {
        // Another game on this computer may have renewed it.
        saved = load();
        Saved now = saved;
        if (!now.isSignedIn()) {
            throw new Trouble("You are not signed in to ChatGPT. Use /procedure signin.");
        }
        if (!now.allowed) {
            throw new Trouble("You are signed in, but Pathwalker may not use your ChatGPT plan. Use /procedure signin to allow it.");
        }
        long left = now.expiresAt - System.currentTimeMillis();
        if (left > EARLY_MILLIS && !renew) {
            return now.access;
        }
        try {
            Http.Answer tokens = Http.post(endpoints.token(), Map.of("grant_type", "refresh_token", "client_id", now.client,
                    "refresh_token", now.refresh, "resource", endpoints.api()));
            if (tokens.status() == 200) {
                boolean allowed = !tokens.body().has("scope") || Arrays.asList(Http.text(tokens.body(), "scope").split(" ")).contains(USE_PLAN);
                store(new Saved(now.host, now.client, now.subject, now.access, now.refresh, 0, allowed), tokens.body());
                return saved.access;
            }
            LOGGER.warn("Renewing the ChatGPT sign-in failed with {} {}, request {}", tokens.status(), tokens.error(), tokens.id());
            if (OVER.contains(tokens.error())) {
                save(now.withoutTokens());
                throw new Trouble("You are not signed in to ChatGPT any more. Use /procedure signin.");
            }
            if (left > 0 && !renew) {
                return now.access;
            }
            throw new Trouble("I couldn't renew your ChatGPT sign-in (" + tokens.status() + " " + tokens.error() + "). Try again later.");
        } catch (IOException e) {
            throw new Trouble("I couldn't reach OpenAI: " + e, e);
        }
    }

    /**
     * Ends the sign-in, here and at OpenAI.
     *
     * @param forget also forget which account it was, so that another one can be used
     * @return whether OpenAI has confirmed it
     */
    public synchronized boolean signOut(boolean forget) throws Trouble, InterruptedException {
        Saved now = saved = load();
        boolean confirmed = !now.isSignedIn();
        if (!confirmed) {
            try {
                String address = Http.text(Http.send(Http.to(endpoints.discovery()).build()).body(), "revocation_endpoint");
                URI revoke = URI.create(address);
                // Only to where the token came from.
                if (endpoints.token().getScheme().equals(revoke.getScheme()) && endpoints.token().getAuthority().equals(revoke.getAuthority())) {
                    confirmed = Http.post(revoke, Map.of("token", now.refresh, "token_type_hint", "refresh_token",
                            "client_id", now.client)).status() == 200;
                }
            } catch (IOException | IllegalArgumentException e) {
                LOGGER.warn("Could not tell OpenAI about signing out: {}", e.toString());
            }
        }
        save(forget ? new Saved(now.host, null, null, null, null, 0, false) : now.withoutTokens());
        return confirmed;
    }

    // Keeping it

    private Saved load() {
        if (Files.exists(file)) {
            try {
                Saved read = GSON.fromJson(Files.readString(file), Saved.class);
                if (read != null) {
                    return read;
                }
            } catch (IOException | JsonParseException e) {
                // Without the cause, which may quote from the file.
                LOGGER.error("Could not read {}. You have to sign in to ChatGPT again.", file);
            }
        }
        return new Saved(null, null, null, null, null, 0, false);
    }

    private synchronized void save(Saved next) throws Trouble {
        try {
            Files.createDirectories(file.getParent());
            // Files made this way can only be read by the player.
            Path fresh = Files.createTempFile(file.getParent(), "chatgpt", ".tmp");
            try {
                Files.writeString(fresh, GSON.toJson(next));
                try {
                    Files.move(fresh, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(fresh);
            }
            saved = next;
        } catch (IOException e) {
            throw new Trouble("I couldn't save the ChatGPT sign-in in " + file + ": " + e, e);
        }
    }

    private static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
