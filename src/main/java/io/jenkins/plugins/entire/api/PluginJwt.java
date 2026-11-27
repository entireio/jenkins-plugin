package io.jenkins.plugins.entire.api;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import net.sf.json.JSONObject;

final class PluginJwt {
    private static final Duration BACKDATE = Duration.ofSeconds(30);
    // Entire requires exp within 5 minutes of iat.
    private static final Duration LIFETIME = Duration.ofMinutes(4);

    private PluginJwt() {}

    static String audience(URI core) {
        return core + "/api/authz/sts";
    }

    static String sign(PrivateKey key, URI core, String slug, String installationId, Instant now) {
        Instant issuedAt = now.minus(BACKDATE);
        JSONObject header = new JSONObject().element("alg", "EdDSA");
        JSONObject claims = new JSONObject()
                .element("iss", "urn:entire:plugin:" + slug)
                .element("aud", audience(core))
                .element("plugin_id", slug)
                .element("installation_id", installationId)
                .element("iat", issuedAt.getEpochSecond())
                .element("exp", issuedAt.plus(LIFETIME).getEpochSecond());
        String signingInput = encode(header.toString().getBytes(StandardCharsets.UTF_8)) + "."
                + encode(claims.toString().getBytes(StandardCharsets.UTF_8));
        try {
            Signature signer = Signature.getInstance("Ed25519");
            signer.initSign(key);
            signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return signingInput + "." + encode(signer.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not sign the plugin JWT", e);
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
