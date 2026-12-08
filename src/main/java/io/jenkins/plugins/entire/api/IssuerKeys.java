package io.jenkins.plugins.entire.api;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.sf.json.JSONArray;
import net.sf.json.JSONException;
import net.sf.json.JSONObject;

/** Caches the signing keys each trusted Entire issuer publishes at {@code /.well-known/jwks.json}. */
public final class IssuerKeys {
    private static final Logger LOGGER = Logger.getLogger(IssuerKeys.class.getName());
    private static final Duration TTL = Duration.ofHours(1);
    private static final Duration REFETCH_INTERVAL = Duration.ofSeconds(30);
    private static final Duration RETRY_AFTER_FAILURE = Duration.ofSeconds(10);
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_JWKS_BYTES = 1 << 20;
    private static final byte[] ED25519_SPKI_PREFIX = {
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };

    public static final class UnavailableException extends Exception {
        private static final long serialVersionUID = 1L;

        UnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final Supplier<HttpClient> http;
    private final Clock clock;
    private final ConcurrentMap<String, KeySet> byIssuer = new ConcurrentHashMap<>();

    public IssuerKeys(Supplier<HttpClient> http, Clock clock) {
        this.http = http;
        this.clock = clock;
    }

    /**
     * @param issuer an issuer already checked against the trusted list
     * @return the key, or {@code null} when the issuer publishes no key with that ID
     * @throws UnavailableException when the keys could not be fetched and no cached key matches
     */
    public PublicKey key(String issuer, String kid) throws UnavailableException, InterruptedException {
        KeySet keySet = byIssuer.computeIfAbsent(issuer, KeySet::new);
        try {
            return keySet.key(kid);
        } finally {
            if (keySet.neverFetched()) {
                byIssuer.remove(issuer, keySet);
            }
        }
    }

    private final class KeySet {
        private final URI url;
        private Map<String, PublicKey> keys = Map.of();
        private Instant fetchedAt;
        private Instant failedAt;
        private IOException failure;

        KeySet(String issuer) {
            url = URI.create(issuer + "/.well-known/jwks.json");
        }

        synchronized PublicKey key(String kid) throws UnavailableException, InterruptedException {
            Instant now = clock.instant();
            PublicKey cached = keys.get(kid);
            boolean fresh = fetchedAt != null && now.isBefore(fetchedAt.plus(TTL));
            if (cached != null && fresh) {
                return cached;
            }
            if (cached == null && fresh && now.isBefore(fetchedAt.plus(REFETCH_INTERVAL))) {
                return null;
            }
            if (failedAt == null || !now.isBefore(failedAt.plus(RETRY_AFTER_FAILURE))) {
                try {
                    keys = fetch();
                    fetchedAt = now;
                    failedAt = null;
                    failure = null;
                    return keys.get(kid);
                } catch (IOException e) {
                    failedAt = now;
                    failure = e;
                }
            }
            if (cached != null) {
                LOGGER.log(
                        Level.WARNING,
                        "Could not refresh Entire signing keys from {0}, so using a cached key: {1}",
                        new Object[] {url, failure});
                return cached;
            }
            throw new UnavailableException("Could not fetch Entire signing keys from " + url, failure);
        }

        synchronized boolean neverFetched() {
            return fetchedAt == null;
        }

        private Map<String, PublicKey> fetch() throws IOException, InterruptedException {
            HttpRequest request = HttpRequest.newBuilder(url)
                    .timeout(TIMEOUT)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<InputStream> response = http.get().send(request, HttpResponse.BodyHandlers.ofInputStream());
            byte[] body;
            try (InputStream in = response.body()) {
                body = in.readNBytes(MAX_JWKS_BYTES + 1);
            }
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode());
            }
            if (body.length > MAX_JWKS_BYTES) {
                throw new IOException("The key set exceeds " + MAX_JWKS_BYTES + " bytes");
            }
            try {
                return parse(JSONObject.fromObject(new String(body, StandardCharsets.UTF_8)));
            } catch (JSONException e) {
                throw new IOException("The key set is not JSON", e);
            }
        }
    }

    static Map<String, PublicKey> parse(JSONObject jwks) {
        Map<String, PublicKey> keys = new HashMap<>();
        JSONArray array = jwks.optJSONArray("keys");
        if (array == null) {
            return keys;
        }
        for (Object element : array) {
            if (!(element instanceof JSONObject jwk)) {
                continue;
            }
            String kid = jwk.optString("kid", "");
            String use = jwk.optString("use", "sig");
            if (!"OKP".equals(jwk.optString("kty"))
                    || !"Ed25519".equals(jwk.optString("crv"))
                    || kid.isEmpty()
                    || !"sig".equals(use)) {
                continue;
            }
            PublicKey key = ed25519(jwk.optString("x", ""));
            if (key != null) {
                keys.put(kid, key);
            }
        }
        return keys;
    }

    private static PublicKey ed25519(String x) {
        byte[] raw;
        try {
            raw = Base64.getUrlDecoder().decode(x);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (raw.length != 32) {
            return null;
        }
        byte[] spki = new byte[ED25519_SPKI_PREFIX.length + raw.length];
        System.arraycopy(ED25519_SPKI_PREFIX, 0, spki, 0, ED25519_SPKI_PREFIX.length);
        System.arraycopy(raw, 0, spki, ED25519_SPKI_PREFIX.length, raw.length);
        try {
            return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spki));
        } catch (GeneralSecurityException e) {
            return null;
        }
    }
}
