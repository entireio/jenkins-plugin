package io.jenkins.plugins.entire.connect;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

import com.cloudbees.hudson.plugins.folder.Folder;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.CredentialsStore;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.domains.Domain;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import hudson.ExtensionList;
import io.jenkins.plugins.entire.Ed25519KeyPair;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import io.jenkins.plugins.entire.api.Jws;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import jenkins.model.Jenkins;
import jenkins.model.JenkinsLocationConfiguration;
import net.sf.json.JSONObject;
import org.htmlunit.HttpMethod;
import org.htmlunit.Page;
import org.htmlunit.WebRequest;
import org.htmlunit.html.DomElement;
import org.htmlunit.html.HtmlForm;
import org.htmlunit.html.HtmlInput;
import org.htmlunit.html.HtmlPage;
import org.htmlunit.util.NameValuePair;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class EntireConnectActionTest {
    private static final String PAGE = "entire-connect/?context=&credential=entire";
    private static final String SLUG = ReceiptVerifierTest.SLUG;
    private static final String INSTALLATION = "ins_01ABC";
    private static final String CONNECT_URL =
            "https://entire.io/plugin-templates/jenkins/connect?connect_handle=3f1c9a52-7d0e-4b8a-9c61-2e5b8f0d4a17";

    private JenkinsRule r;
    private KeyPair core;
    private Ed25519KeyPair pair;
    private HttpServer entire;
    private volatile int status;
    private volatile String response;
    private volatile Map<String, String> responseHeaders;
    private volatile String received;
    private volatile String token;

    @BeforeEach
    void setUp(JenkinsRule r) throws Exception {
        this.r = r;
        core = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        EntireConnectAction action = ExtensionList.lookupSingleton(EntireConnectAction.class);
        action.trustedCore = ReceiptVerifierTest.CORE::equals;
        action.keys = (issuer, kid) -> ReceiptVerifierTest.CORE.equals(issuer) && ReceiptVerifierTest.KID.equals(kid)
                ? core.getPublic()
                : null;
        JenkinsLocationConfiguration.get().setUrl("https://jenkins.example.com/ci/");
        pair = Ed25519KeyPair.generate();
        SystemCredentialsProvider.getInstance().getCredentials().add(credentials("entire", pair));
        SystemCredentialsProvider.getInstance().save();

        status = 201;
        response = new JSONObject()
                .element("connect_handle", "3f1c9a52-7d0e-4b8a-9c61-2e5b8f0d4a17")
                .element("connect_url", CONNECT_URL)
                .toString();
        responseHeaders = Map.of();
        entire = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        entire.createContext("/", this::handle);
        entire.start();
        System.setProperty(
                EntireConnectAction.WEB_APP_PROPERTY,
                "http://127.0.0.1:" + entire.getAddress().getPort() + "/");
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(EntireConnectAction.WEB_APP_PROPERTY);
        entire.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        received = exchange.getRequestMethod() + " " + exchange.getRequestURI().getRawPath() + " " + contentType;
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        token = JSONObject.fromObject(body).optString("connect_token", null);
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        responseHeaders.forEach(exchange.getResponseHeaders()::set);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Test
    void theUpdateDialogLinksToTheConnectPage() throws Exception {
        try (JenkinsRule.WebClient wc = webClient()) {
            HtmlPage update = wc.goTo("credentials/store/system/domain/_/credential/entire/updateDialog");
            assertThat(update.<DomElement>querySelector("a.entire-connect").getAttribute("href"), endsWith("/" + PAGE));

            HtmlPage create = wc.goTo(
                    "credentials/store/system/domain/_/dialog2?kind=" + EntirePluginCredentials.class.getName());
            assertThat(create.querySelector("a.entire-connect"), nullValue());
        }
    }

    @Test
    void connectSendsTheAdministratorToEntireWithALinkSignedByANewKey() throws Exception {
        try (JenkinsRule.WebClient wc = webClient()) {
            HtmlPage page = wc.goTo(PAGE);
            assertThat(page.getElementById("entire-continue"), nullValue());

            HtmlPage prepared = prepare(wc, page, true);

            DomElement connect = prepared.getElementById("entire-continue");
            assertThat(connect.getAttribute("href"), is(CONNECT_URL));
            assertThat(connect.getAttribute("target"), is("_self"));
            String[] link = token.split("\\.");
            assertThat(received, is("POST /api/v1/plugin-templates/jenkins/connect/handles application/json"));
            JSONObject claims = json(link[1]);
            assertThat(claims.getString("template"), is("jenkins"));
            assertThat(claims.getString("base_url"), is("https://jenkins.example.com/ci"));
            assertThat(claims.getBoolean("webhooks"), is(true));
            assertThat(json(link[0]).getJSONObject("jwk").getString("x"), not(rawKey(pair)));
        }
        assertThat(systemCredentials().getPublicKey(), is(pair.getPublicKey()));
    }

    @Test
    void showsWhyEntireDidNotStartTheConnection() throws Exception {
        try (JenkinsRule.WebClient wc = webClient()) {
            HtmlPage page = wc.goTo(PAGE);

            status = 400;
            response = "{\"error\": \"connect_token is not a JWT\"}";
            assertThat(startFailure(wc, page), containsString("HTTP 400: connect_token is not a JWT."));

            status = 429;
            response = "{\"error\": \"Too many connect requests.\"}";
            responseHeaders = Map.of("Retry-After", "60");
            assertThat(
                    startFailure(wc, page),
                    containsString("HTTP 429: Too many connect requests. Try again in 60 seconds."));

            status = 503;
            response = "<html>Service Unavailable</html>";
            responseHeaders = Map.of();
            assertThat(startFailure(wc, page), containsString("Entire answered HTTP 503."));

            status = 201;
            response = "{\"connect_url\": \"javascript:alert(1)\"}";
            assertThat(startFailure(wc, page), containsString("Could not start the connection with Entire"));

            entire.stop(0);
            assertThat(startFailure(wc, page), containsString("Could not start the connection with Entire"));
        }
    }

    @Test
    void theCallbackStoresTheInstallationAndTheNewKeyFromTheReceiptOnce() throws Exception {
        String key;
        try (JenkinsRule.WebClient wc = webClient()) {
            String link = start(wc, wc.goTo(PAGE), false);
            String state = state(link);
            key = key(link);

            HtmlPage connected = wc.goTo(callback(receipt(state), state));
            assertThat(connected.getElementById("entire-connection").getTextContent(), containsString(SLUG));
            assertThat(connected.getElementById("entire-continue"), nullValue());

            assertThat(failure(wc, callback(receipt(state), state)), containsString("did not start in this browser"));
        }
        EntirePluginCredentials saved = systemCredentials();
        assertThat(saved.getPluginSlug(), is(SLUG));
        assertThat(saved.getInstallationId(), is(INSTALLATION));
        assertThat(saved.getCoreUrl(), is(ReceiptVerifierTest.CORE));
        assertThat(rawKey(saved.getPublicKey()), is(key));
        assertThat(saved.getDescription(), is("Entire"));
    }

    @Test
    void theCallbackRefusesAStateFromAnotherBrowserSession() throws Exception {
        String state;
        try (JenkinsRule.WebClient wc = webClient()) {
            state = state(start(wc, wc.goTo(PAGE), true));
        }
        try (JenkinsRule.WebClient other = webClient()) {
            assertThat(
                    failure(other, callback(receipt(state), state)), containsString("did not start in this browser"));
        }
        assertThat(systemCredentials().getPluginSlug(), nullValue());
    }

    @Test
    void theCallbackRefusesAReceiptForAnotherState() throws Exception {
        try (JenkinsRule.WebClient wc = webClient()) {
            String state = state(start(wc, wc.goTo(PAGE), true));

            assertThat(failure(wc, callback(receipt("other"), state)), containsString("different connection"));
        }
        assertThat(systemCredentials().getPluginSlug(), nullValue());
    }

    @Test
    void aCancelledConsentChangesNothing() throws Exception {
        try (JenkinsRule.WebClient wc = webClient()) {
            String state = state(start(wc, wc.goTo(PAGE), true));

            assertThat(
                    failure(wc, "entire-connect/callback?error=access_denied&state=" + encode(state)),
                    containsString("cancelled"));
        }
        assertThat(systemCredentials().getPluginSlug(), nullValue());
        assertThat(systemCredentials().getPublicKey(), is(pair.getPublicKey()));
    }

    @Test
    void eachConnectionHasItsOwnKey() throws Exception {
        try (JenkinsRule.WebClient wc = webClient()) {
            String first = start(wc, wc.goTo(PAGE), true);
            String second = start(wc, wc.goTo(PAGE), true);
            assertThat(key(second), not(key(first)));

            wc.goTo(callback(receipt(state(second)), state(second)));
            assertThat(rawKey(systemCredentials().getPublicKey()), is(key(second)));

            wc.goTo(callback(receipt(state(first)), state(first)));
            assertThat(rawKey(systemCredentials().getPublicKey()), is(key(first)));
        }
    }

    @Test
    void aPlainHttpJenkinsWithoutWebhooksConnectsByPastingTheReceipt() throws Exception {
        JenkinsLocationConfiguration.get().setUrl("http://jenkins.corp:8080/");
        try (JenkinsRule.WebClient wc = webClient()) {
            HtmlPage page = wc.goTo(PAGE);
            assertThat(page.getElementById("entire-webhooks"), nullValue());

            HtmlPage prepared = prepare(wc, page, true);
            assertThat(prepared.getElementById("entire-continue").getAttribute("target"), is("_blank"));
            JSONObject claims = json(token.split("\\.")[1]);
            assertThat(claims.getString("base_url"), is("http://jenkins.corp:8080"));
            assertThat(claims.getBoolean("webhooks"), is(false));

            HtmlForm paste = page.getFormByName("entire-paste");
            List<NameValuePair> params = hiddenFields(paste);
            params.add(new NameValuePair("receipt", receipt(claims.getString("state"))));
            HtmlPage connected = wc.getPage(post(page, paste, params));
            assertThat(connected.getElementById("entire-connection").getTextContent(), containsString(INSTALLATION));
        }
        assertThat(systemCredentials().getInstallationId(), is(INSTALLATION));
    }

    @Test
    void connectsACredentialInAFolder() throws Exception {
        Folder folder = r.jenkins.createProject(Folder.class, "team");
        CredentialsStore store = folderStore(folder);
        store.addCredentials(Domain.global(), credentials("folder-entire", Ed25519KeyPair.generate()));

        try (JenkinsRule.WebClient wc = webClient()) {
            String state = state(start(wc, wc.goTo("entire-connect/?context=team&credential=folder-entire"), true));
            wc.goTo(callback(receipt(state), state));
        }

        EntirePluginCredentials saved =
                (EntirePluginCredentials) store.getCredentials(Domain.global()).get(0);
        assertThat(saved.getInstallationId(), is(INSTALLATION));
        assertThat(systemCredentials().getInstallationId(), nullValue());
    }

    @Test
    void needsPermissionToUpdateCredentials() throws Exception {
        r.jenkins.setSecurityRealm(r.createDummySecurityRealm());
        r.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ)
                .everywhere()
                .to("reader")
                .grant(Jenkins.READ, CredentialsProvider.VIEW, CredentialsProvider.UPDATE)
                .everywhere()
                .to("admin"));

        try (JenkinsRule.WebClient wc = webClient().login("reader")) {
            wc.setThrowExceptionOnFailingStatusCode(false);
            assertThat(wc.goTo(PAGE).getWebResponse().getStatusCode(), is(403));
        }
        try (JenkinsRule.WebClient wc = webClient().login("admin")) {
            assertThat(wc.goTo(PAGE).getFormByName("entire-connect"), notNullValue());
        }
    }

    @Test
    void explainsAMissingJenkinsUrl() throws Exception {
        JenkinsLocationConfiguration.get().setUrl(null);
        try (JenkinsRule.WebClient wc = webClient()) {
            HtmlPage page = wc.goTo(PAGE);
            assertThat(page.getElementById("entire-base-url-problem").getTextContent(), containsString("Jenkins URL"));
        }
    }

    private JenkinsRule.WebClient webClient() {
        JenkinsRule.WebClient wc = r.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        return wc;
    }

    /** Prepares a connection and returns the connect token Jenkins gave Entire. */
    private String start(JenkinsRule.WebClient wc, HtmlPage page, boolean webhooks) throws Exception {
        HtmlPage prepared = prepare(wc, page, webhooks);
        assertThat(prepared.getElementById("entire-continue").getAttribute("href"), is(CONNECT_URL));
        return token;
    }

    private HtmlPage prepare(JenkinsRule.WebClient wc, HtmlPage page, boolean webhooks) throws Exception {
        Page response = submitConnect(wc, page, webhooks);
        assertThat(response.getWebResponse().getStatusCode(), is(302));
        String location = response.getWebResponse().getResponseHeaderValue("Location");
        assertThat(location, startsWith(r.contextPath + "/entire-connect/?context="));
        return wc.getPage(page.getFullyQualifiedUrl(location));
    }

    private static String startFailure(JenkinsRule.WebClient wc, HtmlPage page) throws Exception {
        Page response = submitConnect(wc, page, true);
        assertThat(response.getWebResponse().getStatusCode(), not(302));
        return response.getWebResponse().getContentAsString();
    }

    private static Page submitConnect(JenkinsRule.WebClient wc, HtmlPage page, boolean webhooks) throws Exception {
        HtmlForm form = page.getFormByName("entire-connect");
        List<NameValuePair> params = hiddenFields(form);
        if (webhooks) {
            params.add(new NameValuePair("webhooks", "true"));
        }
        wc.getOptions().setRedirectEnabled(false);
        wc.setThrowExceptionOnFailingStatusCode(false);
        try {
            return wc.getPage(post(page, form, params));
        } finally {
            wc.getOptions().setRedirectEnabled(true);
            wc.setThrowExceptionOnFailingStatusCode(true);
        }
    }

    private static WebRequest post(HtmlPage page, HtmlForm form, List<NameValuePair> params) throws Exception {
        URL action = page.getFullyQualifiedUrl(form.getActionAttribute());
        WebRequest request = new WebRequest(action, HttpMethod.POST);
        request.setRequestParameters(params);
        return request;
    }

    private static List<NameValuePair> hiddenFields(HtmlForm form) {
        List<NameValuePair> params = new ArrayList<>();
        for (DomElement element : form.getElementsByTagName("input")) {
            if (element instanceof HtmlInput input && "hidden".equals(input.getTypeAttribute())) {
                params.add(new NameValuePair(input.getNameAttribute(), input.getValue()));
            }
        }
        return params;
    }

    private static String failure(JenkinsRule.WebClient wc, String path) throws Exception {
        wc.setThrowExceptionOnFailingStatusCode(false);
        try {
            return wc.goTo(path).getWebResponse().getContentAsString();
        } finally {
            wc.setThrowExceptionOnFailingStatusCode(true);
        }
    }

    private static String key(String link) {
        return json(link.split("\\.")[0]).getJSONObject("jwk").getString("x");
    }

    private static String state(String link) {
        return json(link.split("\\.")[1]).getString("state");
    }

    private String receipt(String state) {
        return Jws.signEd25519(
                core.getPrivate(),
                ReceiptVerifierTest.header(),
                ReceiptVerifierTest.claims(Instant.now(), SLUG, INSTALLATION, state));
    }

    private static String callback(String receipt, String state) {
        return "entire-connect/callback?receipt=" + encode(receipt) + "&state=" + encode(state);
    }

    private static String rawKey(Ed25519KeyPair pair) {
        return rawKey(pair.getPublicKey());
    }

    private static String rawKey(String publicKeyPem) {
        byte[] spki = Base64.getDecoder()
                .decode(publicKeyPem
                        .replace("-----BEGIN PUBLIC KEY-----", "")
                        .replace("-----END PUBLIC KEY-----", "")
                        .replaceAll("\\s", ""));
        byte[] raw = new byte[32];
        System.arraycopy(spki, spki.length - 32, raw, 0, 32);
        return Jws.base64Url(raw);
    }

    private static JSONObject json(String part) {
        return JSONObject.fromObject(new String(Base64.getUrlDecoder().decode(part), StandardCharsets.UTF_8));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static EntirePluginCredentials credentials(String id, Ed25519KeyPair pair) {
        return new EntirePluginCredentials(
                CredentialsScope.GLOBAL, id, "Entire", pair.getPrivateKey(), pair.getPublicKey());
    }

    private static EntirePluginCredentials systemCredentials() {
        return SystemCredentialsProvider.getInstance().getCredentials().stream()
                .filter(EntirePluginCredentials.class::isInstance)
                .map(EntirePluginCredentials.class::cast)
                .findFirst()
                .orElseThrow();
    }

    private static CredentialsStore folderStore(Folder folder) {
        for (CredentialsStore store : CredentialsProvider.lookupStores(folder)) {
            if (store.getContext() == folder) {
                return store;
            }
        }
        throw new AssertionError("no credentials store for " + folder);
    }
}
