package io.jenkins.plugins.entire.api;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import net.sf.json.JSONArray;
import net.sf.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class IssuerKeysTest {
    private static final String KID = "k1";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-08T00:00:00Z"));
    private final AtomicInteger fetches = new AtomicInteger();
    private volatile int status = 200;
    private PublicKey key;
    private HttpServer server;
    private String base;
    private IssuerKeys keys;

    @BeforeEach
    void start() throws Exception {
        key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
        byte[] body = jwks(key).getBytes(StandardCharsets.UTF_8);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            fetches.incrementAndGet();
            boolean serves = exchange.getRequestURI().getPath().equals("/real/.well-known/jwks.json");
            int code = serves ? status : 404;
            byte[] payload = code == 200 ? body : new byte[0];
            exchange.sendResponseHeaders(code, payload.length == 0 ? -1 : payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        keys = new IssuerKeys(HttpClient::newHttpClient, clock);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void forgetsAnIssuerWhoseKeysNeverArrived() {
        String issuer = base + "/made-up";

        assertThrows(IssuerKeys.UnavailableException.class, () -> keys.key(issuer, KID));
        assertThrows(IssuerKeys.UnavailableException.class, () -> keys.key(issuer, KID));

        assertThat(fetches.get(), is(2));
    }

    @Test
    void keepsAnIssuerWhoseRefreshFails() throws Exception {
        String issuer = base + "/real";
        assertThat(keys.key(issuer, KID), is(key));

        clock.advance(Duration.ofHours(2));
        status = 503;

        assertThat(keys.key(issuer, KID), is(key));
        assertThat(keys.key(issuer, KID), is(key));
        assertThat(fetches.get(), is(2));
    }

    private static String jwks(PublicKey key) {
        byte[] spki = key.getEncoded();
        byte[] x = Arrays.copyOfRange(spki, spki.length - 32, spki.length);
        JSONObject jwk = new JSONObject()
                .element("kty", "OKP")
                .element("crv", "Ed25519")
                .element("kid", KID)
                .element("x", Base64.getUrlEncoder().withoutPadding().encodeToString(x));
        return new JSONObject().element("keys", new JSONArray().element(jwk)).toString();
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
