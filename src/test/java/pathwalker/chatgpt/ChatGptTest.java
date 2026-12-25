package pathwalker.chatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Signing in and asking, with a stand-in for OpenAI. */
class ChatGptTest {
    @TempDir
    Path folder;
    private StandIn openai;
    private Path file;
    private Account account;
    private Assistant assistant;

    @BeforeEach
    void open() throws Exception {
        openai = new StandIn();
        file = folder.resolve("sub").resolve("chatgpt.json");
        account = new Account(file, openai.endpoints());
        assistant = new Assistant(account);
    }

    @AfterEach
    void close() {
        assertEquals(List.of(), openai.complaints);
        openai.close();
    }

    private Assistant.Reply ask() throws Exception {
        return assistant.ask("", "rules", "input", "form", "about", new JsonObject());
    }

    private String problem() {
        return assertThrows(Trouble.class, this::ask).getMessage();
    }

    private String signInProblem() {
        return assertThrows(Trouble.class, () -> account.signIn(openai::browse)).getMessage();
    }

    @Test
    void signsInAndAsks() throws Exception {
        assertTrue(problem().contains("signin"));
        account.signIn(openai::browse);
        assertTrue(account.isAllowed());
        openai.answers.add("{\"message\":\"hello\"}");
        assertEquals("hello", ask().arguments().get("message").getAsString());
        JsonObject request = openai.requests.get(0);
        assertEquals("model-a", request.get("model").getAsString());
        assertEquals("rules", request.get("instructions").getAsString());
        assertEquals("form", request.getAsJsonObject("tool_choice").get("name").getAsString());
    }

    @Test
    void keepsTheSignInToThePlayer() throws Exception {
        account.signIn(openai::browse);
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertEquals(1, files.count());
        }
        assertTrue(new Account(file, openai.endpoints()).isAllowed());
    }

    @Test
    void renewsInTime() throws Exception {
        openai.lifetime = 60;
        account.signIn(openai::browse);
        String first = openai.refresh;
        openai.lifetime = 3600;
        openai.answers.add("{}");
        openai.answers.add("{}");
        ask();
        assertNotEquals(first, openai.refresh);
        assertEquals("refresh_token", openai.tokenRequests.get(1).get("grant_type"));
        ask();
        assertEquals(2, openai.tokenRequests.size());
    }

    @Test
    void renewsWhenTurnedDown() throws Exception {
        account.signIn(openai::browse);
        openai.access = "something newer";
        openai.answers.add("{}");
        ask();
        assertEquals(2, openai.tokenRequests.size());
    }

    @Test
    void asksToSignInAgainWhenItIsOver() throws Exception {
        openai.lifetime = 60;
        account.signIn(openai::browse);
        openai.refreshError = "invalid_grant";
        assertTrue(problem().contains("any more"));
        assertFalse(account.isSignedIn());
        openai.refreshError = null;
        account.signIn(openai::browse);
        assertEquals(StandIn.CLIENT, openai.lastSignIn.get("client_id"));
    }

    @Test
    void goesOnWhileTheOldTokenWorks() throws Exception {
        openai.lifetime = 60;
        account.signIn(openai::browse);
        openai.refreshError = "down";
        openai.answers.add("{}");
        ask();
        assertTrue(account.isSignedIn());
    }

    @Test
    void believesOnlyRealAnswers() throws Exception {
        openai.forge = true;
        assertTrue(signInProblem().contains("signature"));
        openai.forge = false;
        openai.audience = "someone else";
        assertTrue(signInProblem().contains("audience"));
        assertFalse(account.isSignedIn());
    }

    @Test
    void takesNoForAnAnswer() throws Exception {
        openai.signInError = "access_denied";
        assertTrue(signInProblem().contains("didn't allow"));
        openai.signInError = null;
        openai.scopes = "openid profile email";
        account.signIn(openai::browse);
        assertTrue(account.isSignedIn());
        assertFalse(account.isAllowed());
        assertTrue(problem().contains("may not use"));
        openai.scopes += " chatgpt.tokens.use.direct";
        account.signIn(openai::browse);
        assertEquals("consent", openai.lastSignIn.get("prompt"));
        assertTrue(account.isAllowed());
    }

    @Test
    void keepsAccountsApart() throws Exception {
        account.signIn(openai::browse);
        openai.subject = "account-2";
        assertTrue(signInProblem().contains("another ChatGPT account"));
        assertTrue(account.signOut(true));
        account.signIn(openai::browse);
        assertEquals("dynamic_agent_client", openai.lastSignIn.get("client_id"));
    }

    @Test
    void signsOut() throws Exception {
        account.signIn(openai::browse);
        String token = openai.refresh;
        assertTrue(account.signOut(false));
        assertTrue(openai.revoked);
        assertFalse(account.isSignedIn());
        assertFalse(Files.readString(file).contains(token));
    }

    @Test
    void explainsProblems() throws Exception {
        account.signIn(openai::browse);
        openai.answers.addAll(List.of("429 subscription_sharing_usage_limit_exceeded", "failed subscription_sharing_usage_limit_exceeded",
                "403 subscription_sharing_user_not_eligible", "broken", "400 other"));
        assertTrue(problem().contains("used up"));
        assertTrue(problem().contains("used up"));
        assertTrue(problem().contains("Plus or Pro"));
        assertTrue(problem().contains("broke off"));
        assertTrue(problem().contains("other"));
    }

    @Test
    void triesAgainWhereThatHelps() throws Exception {
        account.signIn(openai::browse);
        openai.answers.addAll(List.of("503 subscription_sharing_usage_unavailable", "400 subscription_sharing_unsupported_capability tool_choice", "text just words"));
        Assistant.Reply reply = ask();
        assertNull(reply.arguments());
        assertEquals("just words", reply.text());
        assertFalse(openai.requests.get(2).has("tool_choice"));
    }

    @Test
    void listsModels() throws Exception {
        account.signIn(openai::browse);
        assertEquals(List.of(new Assistant.Model("model-a", "A"), new Assistant.Model("model-b", "model-b")), assistant.models());
    }
}
