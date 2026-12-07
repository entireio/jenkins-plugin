package io.jenkins.plugins.entire;

import io.jenkins.plugins.entire.api.Jws;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import net.sf.json.JSONObject;

/** The JWT that asks Entire to connect this Jenkins from a plugin template, signed by the key it registers. */
public final class ConnectLink {
    static final String TYPE = "entire-plugin-connect+jwt";
    private static final Duration BACKDATE = Duration.ofSeconds(30);
    // Entire refuses an exp more than 10 minutes after iat.
    private static final Duration LIFETIME = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    private ConnectLink() {}

    /** @return when a link signed at {@code now} expires */
    public static Instant expiresAt(Instant now) {
        return now.minus(BACKDATE).plus(LIFETIME);
    }

    public static String sign(
            Ed25519KeyPair keyPair, String template, String baseUrl, boolean webhooks, String state, Instant now) {
        Instant issuedAt = now.minus(BACKDATE);
        JSONObject jwk = new JSONObject()
                .element("kty", "OKP")
                .element("crv", "Ed25519")
                .element("x", Jws.base64Url(keyPair.rawPublicKey()));
        JSONObject header =
                new JSONObject().element("alg", "EdDSA").element("typ", TYPE).element("jwk", jwk);
        byte[] jti = new byte[16];
        RANDOM.nextBytes(jti);
        JSONObject claims = new JSONObject()
                .element("template", template)
                .element("base_url", baseUrl)
                .element("webhooks", webhooks)
                .element("state", state)
                .element("iat", issuedAt.getEpochSecond())
                .element("exp", expiresAt(now).getEpochSecond())
                .element("jti", Jws.base64Url(jti));
        return Jws.signEd25519(keyPair.toPrivateKey(), header, claims);
    }
}
