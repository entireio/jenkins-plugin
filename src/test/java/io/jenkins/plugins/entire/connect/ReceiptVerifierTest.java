package io.jenkins.plugins.entire.connect;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.jenkins.plugins.entire.api.Jws;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.function.Consumer;
import net.sf.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ReceiptVerifierTest {
    static final String CORE = "https://us.auth.entire.io";
    static final String KID = "core-key-1";
    static final String SLUG = "jenkins-01jxyz0000000000000000000a";
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    private KeyPair core;
    private ReceiptVerifier.Keys keys;

    @BeforeEach
    void setUp() throws Exception {
        core = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        keys = (issuer, kid) -> CORE.equals(issuer) && KID.equals(kid) ? core.getPublic() : null;
    }

    @Test
    void returnsTheInstallationItNames() throws Exception {
        ReceiptVerifier.Receipt receipt = verify(receipt(c -> {}));

        assertThat(receipt, is(new ReceiptVerifier.Receipt(CORE, SLUG, "ins_01ABC", "state-1", null, null, null)));
    }

    @Test
    void returnsTheProjectItNames() throws Exception {
        String manage = "https://entire.com/gh/acme/-/settings/plugins/" + SLUG + "/installed";
        ReceiptVerifier.Receipt receipt = verify(receipt(c ->
                c.element("project_name", "acme").element("forge", "github").element("manage_url", manage)));

        assertThat(receipt.projectName(), is("acme"));
        assertThat(receipt.forge(), is("github"));
        assertThat(receipt.manageUrl(), is(manage));
    }

    @Test
    void refusesAnUntrustedIssuer() {
        assertThat(
                rejection(receipt(c -> c.element("iss", "https://evil.example"))),
                containsString("not a trusted Entire Core"));
    }

    @Test
    void refusesAnotherKeysSignature() throws Exception {
        KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String forged = Jws.signEd25519(other.getPrivate(), header(), claims());

        assertThat(rejection(forged), containsString("signature is invalid"));
    }

    @Test
    void refusesAnUnknownKid() {
        String receipt = Jws.signEd25519(core.getPrivate(), header().element("kid", "other"), claims());

        assertThat(rejection(receipt), containsString("signature is invalid"));
    }

    @Test
    void refusesAnotherTokenType() {
        String token = Jws.signEd25519(core.getPrivate(), header().element("typ", "JWT"), claims());

        assertThat(rejection(token), containsString("not an install receipt"));
    }

    @Test
    void refusesAnotherTemplate() {
        assertThat(
                rejection(receipt(c -> c.element("template", "teamcity"))),
                containsString("names template teamcity, not jenkins"));
    }

    @Test
    void refusesAReceiptWithoutATemplate() {
        assertThat(rejection(receipt(c -> c.remove("template"))), containsString("names template null"));
    }

    @Test
    void acceptsAPluginSlugThatDoesNotStartWithTheTemplate() throws Exception {
        String slug = "acme-ci-01jx";
        ReceiptVerifier.Receipt receipt =
                verify(receipt(c -> c.element("plugin_id", slug).element("aud", "urn:entire:plugin:" + slug)));

        assertThat(receipt.pluginSlug(), is(slug));
    }

    @Test
    void refusesAReceiptWithoutAPlugin() {
        assertThat(
                rejection(receipt(c -> {
                    c.remove("plugin_id");
                    c.element("aud", "urn:entire:plugin:null");
                })),
                containsString("names no plugin"));
    }

    @Test
    void refusesAnotherAudience() {
        assertThat(
                rejection(receipt(c -> c.element("aud", "urn:entire:plugin:jenkins-other"))),
                containsString("audience"));
    }

    @Test
    void refusesAnExpiredReceipt() {
        long issued = NOW.minusSeconds(600).getEpochSecond();

        assertThat(
                rejection(receipt(c -> c.element("iat", issued).element("exp", issued + 300))),
                containsString("expired"));
    }

    @Test
    void refusesAReceiptValidForTooLong() {
        assertThat(
                rejection(receipt(c -> c.element("exp", NOW.getEpochSecond() + 3600))),
                containsString("longer than 5 minutes"));
    }

    @Test
    void refusesAReceiptWithoutState() {
        assertThat(rejection(receipt(c -> c.remove("state"))), containsString("state"));
    }

    @Test
    void refusesWhatIsNotAJwt() {
        assertThat(rejection("not a receipt"), containsString("not a JWT"));
        assertThat(rejection(null), containsString("not a JWT"));
    }

    private ReceiptVerifier.Receipt verify(String receipt) throws Exception {
        return ReceiptVerifier.verify(receipt, CORE::equals, keys, "jenkins", NOW);
    }

    private String rejection(String receipt) {
        return assertThrows(ReceiptVerifier.InvalidReceiptException.class, () -> verify(receipt))
                .getMessage();
    }

    private String receipt(Consumer<JSONObject> customize) {
        JSONObject claims = claims();
        customize.accept(claims);
        return Jws.signEd25519(core.getPrivate(), header(), claims);
    }

    static JSONObject header() {
        return new JSONObject().element("alg", "EdDSA").element("kid", KID).element("typ", ReceiptVerifier.TYPE);
    }

    private static JSONObject claims() {
        return claims(NOW, SLUG, "ins_01ABC", "state-1");
    }

    static JSONObject claims(Instant now, String slug, String installationId, String state) {
        return new JSONObject()
                .element("iss", CORE)
                .element("aud", "urn:entire:plugin:" + slug)
                .element("sub", installationId)
                .element("installation_id", installationId)
                .element("plugin_id", slug)
                .element("template", "jenkins")
                .element("action", "install")
                .element("project_id", "01JXPROJECT0000000000000000")
                .element("state", state)
                .element("iat", now.getEpochSecond())
                .element("exp", now.plusSeconds(300).getEpochSecond())
                .element("jti", "01JXRECEIPT000000000000000");
    }
}
