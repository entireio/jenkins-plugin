package io.jenkins.plugins.entire.connect;

import io.jenkins.plugins.entire.api.IssuerKeys;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.function.Predicate;
import net.sf.json.JSONException;
import net.sf.json.JSONObject;

/** Checks the install receipt Entire signs when an administrator consents to connect this Jenkins. */
final class ReceiptVerifier {
    static final String TYPE = "entire-install-receipt+jwt";
    private static final Duration LEEWAY = Duration.ofMinutes(1);
    private static final Duration MAX_LIFETIME = Duration.ofMinutes(5);

    /**
     * @param projectName the Entire project's name, or {@code null}
     * @param forge where the project's repositories live, such as {@code github}, or {@code null}
     * @param manageUrl the installation's page in Entire, or {@code null}
     */
    record Receipt(
            String coreUrl,
            String pluginSlug,
            String installationId,
            String state,
            String projectName,
            String forge,
            String manageUrl) {}

    @FunctionalInterface
    interface Keys {
        PublicKey key(String issuer, String kid) throws IssuerKeys.UnavailableException, InterruptedException;
    }

    static final class InvalidReceiptException extends Exception {
        private static final long serialVersionUID = 1L;

        InvalidReceiptException(String message) {
            super(message);
        }
    }

    private ReceiptVerifier() {}

    /**
     * @param trustedCore whether Jenkins may fetch keys from an issuer and act as the installation it names
     * @param template the slug of the template this Jenkins connects from
     */
    static Receipt verify(String receipt, Predicate<String> trustedCore, Keys keys, String template, Instant now)
            throws InvalidReceiptException, InterruptedException {
        String[] parts = receipt == null ? new String[0] : receipt.strip().split("\\.", -1);
        if (parts.length != 3) {
            throw new InvalidReceiptException("it is not a JWT");
        }
        JSONObject header = json(parts[0], "header");
        JSONObject claims = json(parts[1], "claims");
        byte[] signature = decode(parts[2], "signature");

        if (!"EdDSA".equals(string(header, "alg"))) {
            throw new InvalidReceiptException("its algorithm is not EdDSA");
        }
        if (!TYPE.equals(string(header, "typ"))) {
            throw new InvalidReceiptException("it is not an install receipt");
        }
        String kid = string(header, "kid");
        if (kid == null || kid.isEmpty()) {
            throw new InvalidReceiptException("it has no kid");
        }
        String issuer = string(claims, "iss");
        if (issuer == null || !trustedCore.test(issuer)) {
            throw new InvalidReceiptException("its issuer " + issuer + " is not a trusted Entire Core");
        }
        PublicKey key;
        try {
            key = keys.key(issuer, kid);
        } catch (IssuerKeys.UnavailableException e) {
            throw new InvalidReceiptException(e.getMessage() + ": " + e.getCause());
        }
        if (key == null || !verifySignature(key, parts[0] + "." + parts[1], signature)) {
            throw new InvalidReceiptException("its signature is invalid");
        }

        String receiptTemplate = string(claims, "template");
        if (!template.equals(receiptTemplate)) {
            throw new InvalidReceiptException("it names template " + receiptTemplate + ", not " + template);
        }
        String pluginSlug = string(claims, "plugin_id");
        if (pluginSlug == null || pluginSlug.isEmpty()) {
            throw new InvalidReceiptException("it names no plugin");
        }
        if (!("urn:entire:plugin:" + pluginSlug).equals(string(claims, "aud"))) {
            throw new InvalidReceiptException("its audience is not plugin " + pluginSlug);
        }
        Instant issuedAt = epochSeconds(claims, "iat");
        Instant expiresAt = epochSeconds(claims, "exp");
        if (issuedAt == null || expiresAt == null) {
            throw new InvalidReceiptException("it lacks iat or exp");
        }
        if (now.isAfter(expiresAt.plus(LEEWAY))) {
            throw new InvalidReceiptException("it has expired. Connect again");
        }
        if (issuedAt.isAfter(now.plus(LEEWAY))) {
            throw new InvalidReceiptException("it was issued in the future");
        }
        if (Duration.between(issuedAt, expiresAt).compareTo(MAX_LIFETIME) > 0) {
            throw new InvalidReceiptException("it is valid for longer than " + MAX_LIFETIME.toMinutes() + " minutes");
        }
        String installationId = string(claims, "installation_id");
        String state = string(claims, "state");
        if (installationId == null || installationId.isEmpty() || state == null || state.isEmpty()) {
            throw new InvalidReceiptException("it lacks installation_id or state");
        }
        return new Receipt(
                issuer,
                pluginSlug,
                installationId,
                state,
                nonEmpty(string(claims, "project_name")),
                nonEmpty(string(claims, "forge")),
                nonEmpty(string(claims, "manage_url")));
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

    private static Instant epochSeconds(JSONObject claims, String name) {
        Object value = claims.opt(name);
        return value instanceof Number number ? Instant.ofEpochSecond(number.longValue()) : null;
    }

    private static String nonEmpty(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String string(JSONObject object, String name) {
        Object value = object.opt(name);
        return value instanceof String s ? s : null;
    }

    private static JSONObject json(String part, String what) throws InvalidReceiptException {
        try {
            return JSONObject.fromObject(new String(decode(part, what), StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new InvalidReceiptException("its " + what + " is not a JSON object");
        }
    }

    private static byte[] decode(String part, String what) throws InvalidReceiptException {
        try {
            return Base64.getUrlDecoder().decode(part);
        } catch (IllegalArgumentException e) {
            throw new InvalidReceiptException("its " + what + " is not base64url");
        }
    }
}
