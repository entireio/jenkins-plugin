package io.jenkins.plugins.entire;

import hudson.util.Secret;
import java.io.Serializable;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

public final class Ed25519KeyPair implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALGORITHM = "Ed25519";
    private static final String PRIVATE_LABEL = "PRIVATE KEY";
    private static final String PUBLIC_LABEL = "PUBLIC KEY";

    private final Secret privateKey;

    @SuppressWarnings("lgtm[jenkins/plaintext-storage]")
    private final String publicKey;

    private Ed25519KeyPair(PrivateKey privateKey, PublicKey publicKey) {
        this.privateKey = Secret.fromString(pem(PRIVATE_LABEL, privateKey));
        this.publicKey = pem(PUBLIC_LABEL, publicKey);
    }

    public static Ed25519KeyPair generate() {
        try {
            KeyPair pair = KeyPairGenerator.getInstance(ALGORITHM).generateKeyPair();
            return new Ed25519KeyPair(pair.getPrivate(), pair.getPublic());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Ed25519KeyPair of(Secret privateKeyPem, String publicKeyPem) {
        if (privateKeyPem == null || publicKeyPem == null) {
            throw new IllegalArgumentException("Both the private and the public key are required");
        }
        PrivateKey privateKey;
        PublicKey publicKey;
        try {
            KeyFactory factory = KeyFactory.getInstance(ALGORITHM);
            privateKey =
                    factory.generatePrivate(new PKCS8EncodedKeySpec(der(PRIVATE_LABEL, privateKeyPem.getPlainText())));
            publicKey = factory.generatePublic(new X509EncodedKeySpec(der(PUBLIC_LABEL, publicKeyPem)));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Not an Ed25519 key: " + e.getMessage(), e);
        }
        if (!isPair(privateKey, publicKey)) {
            throw new IllegalArgumentException("The public key does not belong to the private key");
        }
        return new Ed25519KeyPair(privateKey, publicKey);
    }

    public Secret getPrivateKey() {
        return privateKey;
    }

    public String getPublicKey() {
        return publicKey;
    }

    PrivateKey toPrivateKey() {
        try {
            return KeyFactory.getInstance(ALGORITHM)
                    .generatePrivate(new PKCS8EncodedKeySpec(der(PRIVATE_LABEL, privateKey.getPlainText())));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    byte[] rawPublicKey() {
        byte[] spki = der(PUBLIC_LABEL, publicKey);
        return Arrays.copyOfRange(spki, spki.length - 32, spki.length);
    }

    private static boolean isPair(PrivateKey privateKey, PublicKey publicKey) {
        try {
            byte[] challenge = new byte[32];
            RANDOM.nextBytes(challenge);
            Signature signer = Signature.getInstance(ALGORITHM);
            signer.initSign(privateKey);
            signer.update(challenge);
            byte[] signature = signer.sign();
            Signature verifier = Signature.getInstance(ALGORITHM);
            verifier.initVerify(publicKey);
            verifier.update(challenge);
            return verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pem(String label, Key key) {
        String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(key.getEncoded());
        return "-----BEGIN " + label + "-----\n" + body + "\n-----END " + label + "-----";
    }

    private static byte[] der(String label, String pem) {
        String begin = "-----BEGIN " + label + "-----";
        String end = "-----END " + label + "-----";
        String trimmed = pem.strip();
        if (!trimmed.startsWith(begin) || !trimmed.endsWith(end)) {
            throw new IllegalArgumentException("Expected a PEM block starting with " + begin);
        }
        String body = trimmed.substring(begin.length(), trimmed.length() - end.length())
                .replaceAll("\\s", "");
        try {
            return Base64.getDecoder().decode(body);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("The " + label + " PEM block is not valid base64", e);
        }
    }
}
