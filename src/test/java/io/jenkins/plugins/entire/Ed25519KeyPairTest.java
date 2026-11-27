package io.jenkins.plugins.entire;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertThrows;

import hudson.util.Secret;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class Ed25519KeyPairTest {
    // RFC 8410 sections 10.1 and 10.3.
    private static final String RFC_PRIVATE =
            "-----BEGIN PRIVATE KEY-----\nMC4CAQAwBQYDK2VwBCIEINTuctv5E1hK1bbY8fdp+K06/nwoy/HU++CXqI9EdVhC\n-----END PRIVATE KEY-----\n";
    private static final String RFC_PUBLIC =
            "-----BEGIN PUBLIC KEY-----\nMCowBQYDK2VwAyEAGb9ECWmEzf6FQbrBZ9w7lshQhqowtrbLDFw4rXAxZuE=\n-----END PUBLIC KEY-----\n";

    @Test
    void generatesPemEncodedPair(JenkinsRule r) {
        Ed25519KeyPair pair = Ed25519KeyPair.generate();

        assertThat(pair.getPublicKey(), startsWith("-----BEGIN PUBLIC KEY-----\n"));
        assertThat(pair.getPublicKey(), endsWith("\n-----END PUBLIC KEY-----"));
        assertThat(pair.getPrivateKey().getPlainText(), startsWith("-----BEGIN PRIVATE KEY-----\n"));
        Ed25519KeyPair.of(pair.getPrivateKey(), pair.getPublicKey());
    }

    @Test
    void acceptsKeysInOpenSslFormat(JenkinsRule r) {
        Ed25519KeyPair pair = Ed25519KeyPair.of(Secret.fromString(RFC_PRIVATE), RFC_PUBLIC);

        assertThat(pair.getPublicKey(), is(RFC_PUBLIC.strip()));
    }

    @Test
    void rejectsKeysFromDifferentPairs(JenkinsRule r) {
        Ed25519KeyPair other = Ed25519KeyPair.generate();

        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> Ed25519KeyPair.of(Secret.fromString(RFC_PRIVATE), other.getPublicKey()));
        assertThat(e.getMessage(), containsString("does not belong"));
    }

    @Test
    void rejectsNonEd25519Keys(JenkinsRule r) throws Exception {
        KeyPair rsa = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        String rsaPublic = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(rsa.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";

        assertThrows(
                IllegalArgumentException.class, () -> Ed25519KeyPair.of(Secret.fromString(RFC_PRIVATE), rsaPublic));
    }

    @Test
    void rejectsTextThatIsNotPem(JenkinsRule r) {
        assertThrows(
                IllegalArgumentException.class,
                () -> Ed25519KeyPair.of(Secret.fromString(RFC_PRIVATE), "ssh-ed25519 AAAA"));
    }
}
