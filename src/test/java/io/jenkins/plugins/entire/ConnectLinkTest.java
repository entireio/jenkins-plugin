package io.jenkins.plugins.entire;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import net.sf.json.JSONObject;
import org.junit.jupiter.api.Test;

class ConnectLinkTest {
    private static final byte[] ED25519_SPKI_PREFIX = {
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    void isSignedByTheKeyInItsJwkHeader() throws Exception {
        Ed25519KeyPair pair = Ed25519KeyPair.generate();

        String[] parts = ConnectLink.sign(pair, "jenkins", "https://acme.corp/jenkins", true, "s1", NOW)
                .split("\\.");

        JSONObject header = json(parts[0]);
        assertThat(header.getString("alg"), is("EdDSA"));
        assertThat(header.getString("typ"), is("entire-plugin-connect+jwt"));
        JSONObject jwk = header.getJSONObject("jwk");
        assertThat(jwk.getString("kty"), is("OKP"));
        assertThat(jwk.getString("crv"), is("Ed25519"));
        assertThat(jwk.has("d"), is(false));

        PublicKey key = publicKey(Base64.getUrlDecoder().decode(jwk.getString("x")));
        String pemBody = pair.getPublicKey()
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s", "");
        assertThat(key.getEncoded(), is(Base64.getDecoder().decode(pemBody)));
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(key);
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2])), is(true));
    }

    @Test
    void carriesTheConnectionAndExpiresWithinTenMinutes() {
        String link = ConnectLink.sign(
                Ed25519KeyPair.generate(), "jenkins", "http://jenkins.corp:8080", false, "state-1", NOW);

        JSONObject claims = json(link.split("\\.")[1]);
        assertThat(claims.getString("template"), is("jenkins"));
        assertThat(claims.getString("base_url"), is("http://jenkins.corp:8080"));
        assertThat(claims.getBoolean("webhooks"), is(false));
        assertThat(claims.getString("state"), is("state-1"));
        assertThat(claims.getLong("iat"), is(NOW.getEpochSecond() - 30));
        assertThat(claims.getLong("exp") - claims.getLong("iat"), is(600L));
        assertThat(claims.getString("jti"), not(is("")));
    }

    @Test
    void usesANewJtiEachTime() {
        Ed25519KeyPair pair = Ed25519KeyPair.generate();
        String first = ConnectLink.sign(pair, "jenkins", "https://a", true, "s", NOW);
        String second = ConnectLink.sign(pair, "jenkins", "https://a", true, "s", NOW);

        assertThat(
                json(first.split("\\.")[1]).getString("jti"),
                not(is(json(second.split("\\.")[1]).getString("jti"))));
    }

    private static JSONObject json(String part) {
        return JSONObject.fromObject(new String(Base64.getUrlDecoder().decode(part), StandardCharsets.UTF_8));
    }

    private static PublicKey publicKey(byte[] raw) throws Exception {
        byte[] spki = new byte[ED25519_SPKI_PREFIX.length + raw.length];
        System.arraycopy(ED25519_SPKI_PREFIX, 0, spki, 0, ED25519_SPKI_PREFIX.length);
        System.arraycopy(raw, 0, spki, ED25519_SPKI_PREFIX.length, raw.length);
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spki));
    }
}
