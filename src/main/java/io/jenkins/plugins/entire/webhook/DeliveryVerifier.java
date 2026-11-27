package io.jenkins.plugins.entire.webhook;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.regex.Pattern;
import net.sf.json.JSONArray;
import net.sf.json.JSONException;
import net.sf.json.JSONObject;

/**
 * Checks the delivery JWT Entire sends with every webhook request, as
 * https://docs.entire.com/guides/api/plugins/webhooks#verify-a-delivery describes.
 */
final class DeliveryVerifier {
    private static final Pattern LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Duration LEEWAY = Duration.ofMinutes(1);
    private static final Duration MAX_LIFETIME = Duration.ofMinutes(5);
    private static final int REPLAY_CAPACITY = 100_000;

    /** A token whose signature is valid, but whose claims are not yet checked. */
    static final class Authenticated {
        private final JSONObject claims;

        private Authenticated(JSONObject claims) {
            this.claims = claims;
        }
    }

    static final class RejectedException extends Exception {
        private static final long serialVersionUID = 1L;

        private final int status;
        private final transient Level level;

        RejectedException(int status, Level level, String reason) {
            super(reason);
            this.status = status;
            this.level = level;
        }

        int status() {
            return status;
        }

        Level level() {
            return level;
        }
    }

    private final DeliveryKeys keys;
    private final Clock clock;
    private final ExpiringSet seenTokens;

    DeliveryVerifier(DeliveryKeys keys, Clock clock) {
        this.keys = keys;
        this.clock = clock;
        this.seenTokens = new ExpiringSet(REPLAY_CAPACITY, false, clock);
    }

    /**
     * @param trustedIssuer whether Jenkins may fetch keys from an issuer and trust what they sign
     */
    Authenticated authenticate(String authorization, Predicate<String> trustedIssuer)
            throws RejectedException, InterruptedException {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw unauthenticated("no bearer token");
        }
        String[] parts = authorization.substring("Bearer ".length()).trim().split("\\.", -1);
        if (parts.length != 3) {
            throw unauthenticated("the bearer token is not a JWT");
        }
        JSONObject header = decodeJson(parts[0], "header");
        JSONObject claims = decodeJson(parts[1], "claims");
        byte[] signature = decode(parts[2], "signature");

        if (!"EdDSA".equals(string(header, "alg"))) {
            throw unauthenticated("the JWT algorithm is not EdDSA");
        }
        String kid = string(header, "kid");
        if (kid == null || kid.isEmpty()) {
            throw unauthenticated("the JWT has no kid");
        }
        String issuer = string(claims, "iss");
        if (issuer == null || !trustedIssuer.test(issuer)) {
            throw unauthenticated("the JWT issuer is not a trusted Entire delivery issuer");
        }
        PublicKey key;
        try {
            key = keys.key(issuer, kid);
        } catch (DeliveryKeys.UnavailableException e) {
            throw new RejectedException(503, Level.WARNING, e.getMessage() + ": " + e.getCause());
        }
        if (key == null) {
            throw unauthenticated("issuer " + issuer + " publishes no key " + kid);
        }
        if (!verifySignature(key, parts[0] + "." + parts[1], signature)) {
            throw unauthenticated("the JWT signature is invalid");
        }
        return new Authenticated(claims);
    }

    /**
     * @param ownSlug whether an {@code aud} value is the slug of a plugin this Jenkins acts as
     * @return the token's audiences that pass {@code ownSlug}
     */
    Set<String> verify(Authenticated token, byte[] body, Predicate<String> ownSlug) throws RejectedException {
        JSONObject claims = token.claims;
        Set<String> audiences = audiences(claims.opt("aud"));
        audiences.removeIf(ownSlug.negate());
        if (audiences.isEmpty()) {
            throw rejected("the JWT audience is not the slug of any configured Entire plugin credential");
        }
        Instant now = clock.instant();
        Instant issuedAt = epochSeconds(claims, "iat");
        Instant expiresAt = epochSeconds(claims, "exp");
        if (issuedAt == null || expiresAt == null) {
            throw rejected("the JWT lacks iat or exp");
        }
        if (now.isAfter(expiresAt.plus(LEEWAY))) {
            throw rejected("the JWT has expired");
        }
        if (issuedAt.isAfter(now.plus(LEEWAY))) {
            throw rejected("the JWT was issued in the future");
        }
        if (Duration.between(issuedAt, expiresAt).compareTo(MAX_LIFETIME) > 0) {
            throw rejected("the JWT is valid for longer than " + MAX_LIFETIME.toMinutes() + " minutes");
        }
        String bodyHash = string(claims, "body_sha256");
        if (bodyHash == null
                || !MessageDigest.isEqual(
                        sha256(body).getBytes(StandardCharsets.US_ASCII),
                        bodyHash.getBytes(StandardCharsets.US_ASCII))) {
            throw rejected("body_sha256 does not match the body");
        }
        String jti = string(claims, "jti");
        if (jti == null || jti.isEmpty()) {
            throw rejected("the JWT has no jti");
        }
        switch (seenTokens.add(jti, expiresAt.plus(LEEWAY))) {
            case PRESENT -> throw rejected("the JWT was already used");
            case FULL ->
                throw new RejectedException(
                        503, Level.WARNING, "too many recent deliveries to remember another JWT ID");
            case ADDED -> {}
        }
        return Set.copyOf(audiences);
    }

    /** Whether {@code issuer} is exactly {@code https://<one DNS label>.<domain>}. */
    static boolean isIssuerUnder(String domain, String issuer) {
        URI uri;
        try {
            uri = new URI(issuer);
        } catch (URISyntaxException e) {
            return false;
        }
        String host = uri.getHost();
        if (host == null || !issuer.equals("https://" + host)) {
            return false;
        }
        String suffix = "." + domain;
        return host.endsWith(suffix)
                && LABEL.matcher(host.substring(0, host.length() - suffix.length()))
                        .matches();
    }

    private static boolean verifySignature(PublicKey key, String signingInput, byte[] signature) {
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private static Set<String> audiences(Object aud) {
        Set<String> values = new HashSet<>();
        if (aud instanceof String single) {
            values.add(single);
        } else if (aud instanceof JSONArray array) {
            for (Object element : array) {
                if (element instanceof String value) {
                    values.add(value);
                }
            }
        }
        return values;
    }

    private static Instant epochSeconds(JSONObject claims, String name) {
        Object value = claims.opt(name);
        return value instanceof Number number ? Instant.ofEpochSecond(number.longValue()) : null;
    }

    private static String string(JSONObject object, String name) {
        Object value = object.opt(name);
        return value instanceof String s ? s : null;
    }

    private static JSONObject decodeJson(String part, String what) throws RejectedException {
        try {
            return JSONObject.fromObject(new String(decode(part, what), StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw unauthenticated("the JWT " + what + " is not a JSON object");
        }
    }

    private static byte[] decode(String part, String what) throws RejectedException {
        try {
            return Base64.getUrlDecoder().decode(part);
        } catch (IllegalArgumentException e) {
            throw unauthenticated("the JWT " + what + " is not base64url");
        }
    }

    static String sha256(byte[] body) {
        try {
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static RejectedException unauthenticated(String reason) {
        return new RejectedException(401, Level.FINE, reason);
    }

    private static RejectedException rejected(String reason) {
        return new RejectedException(401, Level.WARNING, reason);
    }
}
