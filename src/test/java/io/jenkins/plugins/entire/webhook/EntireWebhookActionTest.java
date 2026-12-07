package io.jenkins.plugins.entire.webhook;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.cloudbees.plugins.credentials.Credentials;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.sun.net.httpserver.HttpServer;
import hudson.ExtensionList;
import hudson.security.csrf.DefaultCrumbIssuer;
import io.jenkins.plugins.entire.Ed25519KeyPair;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import net.sf.json.JSONArray;
import net.sf.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.TestExtension;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class EntireWebhookActionTest {
    private static final String SLUG = "jenkins-acme";
    private static final String INSTALLATION = "ins_01ABC";
    private static final String KID = "delivery-key-1";
    private static final String SHA_A = "a".repeat(40);
    private static final String SHA_B = "b".repeat(40);

    private final HttpClient http = HttpClient.newHttpClient();
    private final AtomicInteger jwksRequests = new AtomicInteger();
    private JenkinsRule r;
    private KeyPair keys;
    private HttpServer jwks;
    private String issuer;

    @BeforeEach
    void setUp(JenkinsRule r) throws Exception {
        this.r = r;
        keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        jwks = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwks.createContext("/.well-known/jwks.json", exchange -> {
            jwksRequests.incrementAndGet();
            byte[] body = jwksDocument().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        jwks.start();
        issuer = "http://127.0.0.1:" + jwks.getAddress().getPort();
        action().trustedIssuer = issuer::equals;
        addCredentials("entire", SLUG, INSTALLATION);
        RecordingListener.EVENTS.clear();
    }

    @AfterEach
    void tearDown() {
        jwks.stop(0);
    }

    private static EntireWebhookAction action() {
        return ExtensionList.lookupSingleton(EntireWebhookAction.class);
    }

    @Test
    void deliversAVerifiedRefEventToListeners() throws Exception {
        String body = refDelivery("dlv_1");

        HttpResponse<String> response = post(body, token(body));

        assertThat(response.statusCode(), is(200));
        RefEvent event = (RefEvent) nextEvent();
        assertThat(event.type(), is("ref.updated"));
        assertThat(
                event.delivery(),
                is(new EntireEvent.Delivery(
                        "dlv_1",
                        SLUG,
                        INSTALLATION,
                        "https://us.auth.entire.io",
                        "https://aws-us-east-2.api.entire.io",
                        "evt_1",
                        "ref.updated",
                        Instant.parse("2026-11-27T00:00:00Z"))));
        assertThat(
                event.repository(),
                is(new EntireEvent.Repository(
                        "repo_01M3",
                        "/et/acme/api",
                        "refs/heads/main",
                        "https://aws-us-east-2.entire.io/et/acme/api.git",
                        "entire://aws-us-east-2.entire.io/et/acme/api")));
        assertThat(event.ref(), is("refs/heads/main"));
        assertThat(event.branchName(), is("main"));
        assertThat(event.isTag(), is(false));
        assertThat(event.before(), is(SHA_A));
        assertThat(event.after(), is(SHA_B));
        assertThat(event.isCreation(), is(false));
        assertThat(event.isDeletion(), is(false));
        assertThat(event.forced(), is(true));
        assertThat(event.pusher(), is(new EntireEvent.Account("user_01PUSHER", "octo")));
        assertThat(
                event.commit(),
                is(new EntireEvent.Commit(
                        "[ci] fix {build} null", new EntireEvent.Person("Octo Cat", "octo@example.com"), null)));
    }

    @Test
    void acceptsDeliveriesWithoutACrumbOrAnonymousAccess() throws Exception {
        r.jenkins.setSecurityRealm(r.createDummySecurityRealm());
        r.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy());
        r.jenkins.setCrumbIssuer(new DefaultCrumbIssuer());

        String body = refDelivery("dlv_1");
        assertThat(post(body, token(body)).statusCode(), is(200));
        assertThat(nextEvent(), notNullValue());
    }

    @Test
    void rejectsAForgedSignature() throws Exception {
        PrivateKey forger =
                KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate();
        String body = refDelivery("dlv_1");

        assertRejected(post(body, sign(forger, header(), claims(body))), 401);
    }

    @Test
    void rejectsABodyThatDoesNotMatchItsHash() throws Exception {
        String body = refDelivery("dlv_1");
        String token = token(body);

        assertRejected(post(body.replace(SHA_B, "c".repeat(40)), token), 401);
    }

    @Test
    void rejectsAnotherPluginsAudience() throws Exception {
        String body = refDelivery("dlv_1");

        assertRejected(post(body, token(body, c -> c.element("aud", "someone-else"))), 401);
        assertRejected(post(body, token(body, c -> c.element("aud", "urn:entire:plugin:" + SLUG))), 401);
    }

    @Test
    void acceptsAnAudienceArrayContainingTheSlug() throws Exception {
        String body = refDelivery("dlv_1");

        HttpResponse<String> response =
                post(body, token(body, c -> c.element("aud", JSONArray.fromObject(new String[] {"other", SLUG}))));

        assertThat(response.statusCode(), is(200));
        assertThat(nextEvent(), notNullValue());
    }

    @Test
    void rejectsAnExpiredToken() throws Exception {
        String body = refDelivery("dlv_1");
        long now = Instant.now().getEpochSecond();

        assertRejected(post(body, token(body, c -> c.element("iat", now - 600).element("exp", now - 300))), 401);
    }

    @Test
    void rejectsATokenValidForLongerThanFiveMinutes() throws Exception {
        String body = refDelivery("dlv_1");
        long now = Instant.now().getEpochSecond();

        assertRejected(post(body, token(body, c -> c.element("iat", now).element("exp", now + 3600))), 401);
    }

    @Test
    void rejectsATokenIssuedInTheFuture() throws Exception {
        String body = refDelivery("dlv_1");
        long now = Instant.now().getEpochSecond();

        assertRejected(post(body, token(body, c -> c.element("iat", now + 600).element("exp", now + 900))), 401);
    }

    @Test
    void rejectsAReplayedToken() throws Exception {
        String body = refDelivery("dlv_1");
        String token = token(body);

        assertThat(post(body, token).statusCode(), is(200));
        assertThat(nextEvent(), notNullValue());
        assertRejected(post(body, token), 401);
    }

    @Test
    void acknowledgesARetriedDeliveryWithoutDispatchingItAgain() throws Exception {
        String body = refDelivery("dlv_1");

        assertThat(post(body, token(body)).statusCode(), is(200));
        assertThat(nextEvent(), notNullValue());
        assertThat(post(body, token(body)).statusCode(), is(200));
        assertNoEvent();
    }

    @Test
    void neverFetchesKeysForAnUntrustedIssuer() throws Exception {
        action().trustedIssuer = EntireWebhookAction::isTrustedIssuer;
        String body = refDelivery("dlv_1");

        assertRejected(post(body, token(body, c -> c.element("iss", issuer))), 401);
        assertRejected(post(body, token(body, c -> c.element("iss", "https://evil.entire.io"))), 401);
        assertThat(jwksRequests.get(), is(0));
    }

    @Test
    void rejectsTokensThatAreNotEdDsaOrLackAKeyId() throws Exception {
        String body = refDelivery("dlv_1");

        assertRejected(post(body, sign(keys.getPrivate(), header().element("alg", "none"), claims(body))), 401);
        assertRejected(post(body, sign(keys.getPrivate(), header().element("kid", ""), claims(body))), 401);
        assertRejected(post(body, sign(keys.getPrivate(), header().element("kid", "unknown"), claims(body))), 401);
        assertRejected(post(body, null), 401);
        assertRejected(post(body, "not-a-jwt"), 401);
    }

    @Test
    void asksEntireToRetryWhenTheKeysCannotBeFetched() throws Exception {
        String unreachable;
        try (ServerSocket socket = new ServerSocket(0)) {
            unreachable = "http://127.0.0.1:" + socket.getLocalPort();
        }
        action().trustedIssuer = unreachable::equals;
        String body = refDelivery("dlv_1");

        HttpResponse<String> response = post(body, token(body, c -> c.element("iss", unreachable)));

        assertRejected(response, 503);
        assertThat(response.headers().firstValue("Retry-After").orElse(null), is("30"));
    }

    @Test
    void acknowledgesEventTypesItDoesNotHandle() throws Exception {
        for (String type : new String[] {"installation.created", "trail.opened", "something.new"}) {
            String body = delivery("dlv_" + type, type, new JSONObject().element("anything", "goes"));
            assertThat(post(body, token(body)).statusCode(), is(200));
        }
        assertNoEvent();
    }

    @Test
    void acknowledgesInstallationsNoCredentialConfigures() throws Exception {
        String body = refDelivery("dlv_1").replace(INSTALLATION, "ins_OTHER");

        assertThat(post(body, token(body)).statusCode(), is(200));
        assertNoEvent();
    }

    @Test
    void routesDeliveriesForEachConfiguredPlugin() throws Exception {
        addCredentials("second", "jenkins-other", "ins_02XYZ");
        String body = refDelivery("dlv_1").replace(SLUG, "jenkins-other").replace(INSTALLATION, "ins_02XYZ");

        assertThat(
                post(body, token(body, c -> c.element("aud", "jenkins-other"))).statusCode(), is(200));
        EntireEvent event = nextEvent();
        assertThat(event.delivery().pluginSlug(), is("jenkins-other"));
        assertThat(event.delivery().installationId(), is("ins_02XYZ"));
    }

    @Test
    void rejectsABodyForAnotherPluginThanTheAudience() throws Exception {
        addCredentials("second", "jenkins-other", INSTALLATION);
        String body = refDelivery("dlv_1").replace(SLUG, "jenkins-other");

        assertRejected(post(body, token(body)), 400);
    }

    @Test
    void rejectsAKnownEventMissingRequiredFields() throws Exception {
        String body = delivery("dlv_1", "ref.updated", new JSONObject().element("ref", "refs/heads/main"));

        assertRejected(post(body, token(body)), 400);
    }

    @Test
    void answersOtherMethodsWith405() throws Exception {
        HttpRequest get = HttpRequest.newBuilder(URI.create(r.getURL() + EntireWebhookAction.URL_NAME + "/"))
                .GET()
                .build();

        HttpResponse<String> response = http.send(get, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode(), is(405));
        assertThat(response.headers().firstValue("Allow").orElse(null), is("POST"));
    }

    @Test
    void aFailingListenerDoesNotStopOthers() throws Exception {
        String body = refDelivery("dlv_1");

        assertThat(post(body, token(body)).statusCode(), is(200));
        assertThat(nextEvent(), notNullValue());
    }

    @Test
    void findsCredentialsAddedWithoutAnEventOnceTheLastScanIsOldEnough() throws Exception {
        ConfiguredInstallationsTest.TestClock clock = new ConfiguredInstallationsTest.TestClock(Instant.now());
        ConfiguredInstallations.get().clock = clock;
        List<Credentials> unsaved = SystemCredentialsProvider.getInstance().getCredentials();
        String body = refDelivery("dlv_1");
        assertThat(post(body, token(body)).statusCode(), is(200));
        assertThat(nextEvent(), notNullValue());

        unsaved.add(ConfiguredInstallationsTest.credentials("other", "jenkins-other", "ins_02XYZ"));
        String other = refDelivery("dlv_2").replace(SLUG, "jenkins-other").replace(INSTALLATION, "ins_02XYZ");
        assertRejected(post(other, token(other, c -> c.element("aud", "jenkins-other"))), 401);
        clock.advance(ConfiguredInstallations.MISS_RESCAN_INTERVAL);
        assertThat(
                post(other, token(other, c -> c.element("aud", "jenkins-other")))
                        .statusCode(),
                is(200));
        assertThat(nextEvent().delivery().installationId(), is("ins_02XYZ"));

        unsaved.add(ConfiguredInstallationsTest.credentials("third", SLUG, "ins_03"));
        String third = refDelivery("dlv_3").replace(INSTALLATION, "ins_03");
        assertThat(post(third, token(third)).statusCode(), is(200));
        assertThat(RecordingListener.EVENTS.poll(500, TimeUnit.MILLISECONDS), nullValue());
        clock.advance(ConfiguredInstallations.MISS_RESCAN_INTERVAL);
        assertThat(post(third, token(third)).statusCode(), is(200));
        assertThat(nextEvent().delivery().installationId(), is("ins_03"));
    }

    @TestExtension
    public static class RecordingListener extends EntireEventListener {
        static final BlockingQueue<EntireEvent> EVENTS = new LinkedBlockingQueue<>();

        @Override
        public void onEvent(EntireEvent event) {
            EVENTS.add(event);
        }
    }

    @TestExtension("aFailingListenerDoesNotStopOthers")
    public static class FailingListener extends EntireEventListener {
        @Override
        public void onEvent(EntireEvent event) {
            throw new IllegalStateException("listener failure");
        }
    }

    private void addCredentials(String id, String slug, String installationId) throws IOException {
        Ed25519KeyPair pair = Ed25519KeyPair.generate();
        EntirePluginCredentials credentials =
                new EntirePluginCredentials(CredentialsScope.GLOBAL, id, "", pair.getPrivateKey(), pair.getPublicKey());
        credentials.setPluginSlug(slug);
        credentials.setInstallationId(installationId);
        credentials.setCoreUrl("https://us.auth.entire.io");
        SystemCredentialsProvider provider = SystemCredentialsProvider.getInstance();
        provider.getCredentials().add(credentials);
        provider.save();
    }

    private static EntireEvent nextEvent() throws InterruptedException {
        EntireEvent event = RecordingListener.EVENTS.poll(10, TimeUnit.SECONDS);
        assertThat("an event reached the listener", event, notNullValue());
        return event;
    }

    private static void assertRejected(HttpResponse<String> response, int status) throws InterruptedException {
        assertThat(response.body(), response.statusCode(), is(status));
        assertNoEvent();
    }

    private static void assertNoEvent() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!EntireEventListener.isIdle()) {
            assertThat("listeners returned within 10 seconds", System.nanoTime() < deadline, is(true));
            Thread.sleep(10);
        }
        assertThat(RecordingListener.EVENTS.poll(), nullValue());
    }

    private HttpResponse<String> post(String body, String token) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create(r.getURL() + EntireWebhookAction.URL_NAME + "/"))
                .header("Content-Type", "application/json")
                .header("User-Agent", "Entire-Webhooks/1")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String jwksDocument() {
        byte[] spki = keys.getPublic().getEncoded();
        byte[] x = Arrays.copyOfRange(spki, spki.length - 32, spki.length);
        JSONObject key = new JSONObject()
                .element("kty", "OKP")
                .element("crv", "Ed25519")
                .element("use", "sig")
                .element("alg", "EdDSA")
                .element("kid", KID)
                .element("x", base64Url(x));
        return new JSONObject().element("keys", new JSONArray().element(key)).toString();
    }

    private String token(String body) {
        return token(body, c -> {});
    }

    private String token(String body, Consumer<JSONObject> customize) {
        JSONObject claims = claims(body);
        customize.accept(claims);
        return sign(keys.getPrivate(), header(), claims);
    }

    private static JSONObject header() {
        return new JSONObject().element("alg", "EdDSA").element("kid", KID).element("typ", "JWT");
    }

    private JSONObject claims(String body) {
        long now = Instant.now().getEpochSecond();
        return new JSONObject()
                .element("iss", issuer)
                .element("aud", SLUG)
                .element("iat", now)
                .element("exp", now + 300)
                .element("jti", UUID.randomUUID().toString())
                .element("body_sha256", DeliveryVerifier.sha256(body.getBytes(StandardCharsets.UTF_8)));
    }

    private static String sign(PrivateKey key, JSONObject header, JSONObject claims) {
        String input = base64Url(header.toString().getBytes(StandardCharsets.UTF_8)) + "."
                + base64Url(claims.toString().getBytes(StandardCharsets.UTF_8));
        try {
            Signature signer = Signature.getInstance("Ed25519");
            signer.initSign(key);
            signer.update(input.getBytes(StandardCharsets.US_ASCII));
            return input + "." + base64Url(signer.sign());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String refDelivery(String deliveryId) {
        return """
                {
                  "delivery_id": "%s",
                  "plugin_id": "%s",
                  "installation_id": "%s",
                  "core_url": "https://us.auth.entire.io",
                  "api_url": "https://aws-us-east-2.api.entire.io",
                  "event": {
                    "id": "evt_1",
                    "type": "ref.updated",
                    "time": "2026-11-27T00:00:00Z",
                    "payload": {
                      "repository": {
                        "id": "repo_01M3",
                        "path": "/et/acme/api",
                        "default_branch": "refs/heads/main",
                        "clone_url": "https://aws-us-east-2.entire.io/et/acme/api.git",
                        "entire_clone_url": "entire://aws-us-east-2.entire.io/et/acme/api"
                      },
                      "ref": "refs/heads/main",
                      "before": "%s",
                      "after": "%s",
                      "forced": true,
                      "pusher": {"account": {"id": "user_01PUSHER", "handle": "octo"}},
                      "commit": {
                        "subject": "[ci] fix {build} null",
                        "author": {"name": "Octo Cat", "email": "octo@example.com"}
                      }
                    }
                  }
                }
                """.formatted(deliveryId, SLUG, INSTALLATION, SHA_A, SHA_B);
    }

    private static String delivery(String deliveryId, String type, JSONObject payload) {
        return new JSONObject()
                .element("delivery_id", deliveryId)
                .element("plugin_id", SLUG)
                .element("installation_id", INSTALLATION)
                .element("core_url", "https://us.auth.entire.io")
                .element("api_url", "https://aws-us-east-2.api.entire.io")
                .element(
                        "event",
                        new JSONObject()
                                .element("id", "evt_" + deliveryId)
                                .element("type", type)
                                .element("time", "2026-11-27T00:00:00Z")
                                .element("payload", payload))
                .toString();
    }
}
