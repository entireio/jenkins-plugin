package io.jenkins.plugins.entire.api;

import java.net.URI;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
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
        return Jws.signEd25519(key, header, claims);
    }
}
