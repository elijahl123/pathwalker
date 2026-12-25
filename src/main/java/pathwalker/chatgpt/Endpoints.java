package pathwalker.chatgpt;

import java.net.URI;

/** Where to sign in and where to send requests. Only the tests use other addresses than {@link #OPENAI}. */
public record Endpoints(String issuer, URI authorize, URI token, URI keys, URI discovery, String api) {
    public static final Endpoints OPENAI = new Endpoints("https://auth.openai.com",
            URI.create("https://auth.openai.com/api/accounts/authorize"),
            URI.create("https://auth.openai.com/api/accounts/oauth/token"),
            URI.create("https://auth.openai.com/.well-known/jwks.json"),
            URI.create("https://auth.openai.com/.well-known/openid-configuration"),
            "https://api.openai.com/v1");
}
