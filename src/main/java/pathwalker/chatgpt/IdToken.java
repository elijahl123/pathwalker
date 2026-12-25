package pathwalker.chatgpt;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

/** Checks that the word on who has signed in really comes from OpenAI and is meant for this sign-in. */
final class IdToken {
    private static final int MIN_BITS = 2048;
    private static final long TOLERANCE_SECONDS = 5;

    private IdToken() { }

    /** @return the account, as a name that only OpenAI understands */
    static String subject(String token, JsonObject keys, String issuer, String audience, String nonce, long nowSeconds) throws Trouble {
        try {
            String[] parts = token.split("\\.", -1);
            require(parts.length == 3, "form");
            JsonObject header = decode(parts[0]), claims = decode(parts[1]);
            require(Http.text(header, "alg").equals("RS256"), "kind of signature");
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(KeyFactory.getInstance("RSA").generatePublic(key(keys, Http.text(header, "kid"))));
            signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            require(signature.verify(Base64.getUrlDecoder().decode(parts[2])), "signature");
            require(Http.text(claims, "iss").equals(issuer), "issuer");
            require(isFor(claims.get("aud"), audience), "audience");
            require(claims.get("exp").getAsLong() + TOLERANCE_SECONDS > nowSeconds, "time");
            require(Http.text(claims, "nonce").equals(nonce), "nonce");
            String subject = Http.text(claims, "sub");
            require(!subject.isEmpty(), "subject");
            return subject;
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new Trouble("The answer from signing in could not be checked, so I didn't use it.", e);
        }
    }

    private static boolean isFor(JsonElement audience, String client) {
        if (audience != null && audience.isJsonArray()) {
            return audience.getAsJsonArray().size() == 1 && audience.getAsJsonArray().get(0).getAsString().equals(client);
        }
        return audience != null && audience.getAsString().equals(client);
    }

    private static RSAPublicKeySpec key(JsonObject keys, String id) throws Trouble {
        for (JsonElement element : keys.getAsJsonArray("keys")) {
            JsonObject key = element.getAsJsonObject();
            if (Http.text(key, "kid").equals(id) && Http.text(key, "kty").equals("RSA")) {
                BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(Http.text(key, "n")));
                require(modulus.bitLength() >= MIN_BITS, "key");
                return new RSAPublicKeySpec(modulus, new BigInteger(1, Base64.getUrlDecoder().decode(Http.text(key, "e"))));
            }
        }
        throw new Trouble("The answer from signing in has a signature that OpenAI doesn't list, so I didn't use it.");
    }

    private static JsonObject decode(String part) {
        return JsonParser.parseString(new String(Base64.getUrlDecoder().decode(part), StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static void require(boolean right, String what) throws Trouble {
        if (!right) {
            throw new Trouble("The answer from signing in has the wrong " + what + ", so I didn't use it.");
        }
    }
}
