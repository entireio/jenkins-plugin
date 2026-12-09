package io.jenkins.plugins.entire.connect;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.instanceOf;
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
import io.jenkins.plugins.entire.scm.EntireSCMNavigator;
import io.jenkins.plugins.entire.scm.EntireSCMSource;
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
import java.util.function.Consumer;
import jenkins.branch.OrganizationFolder;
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
import org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class EntireConnectActionTest {
    private static final String PAGE = "entire-connect/?context=&credential=entire";
    private static final String NEW = "entire-connect/?context=";
    private static final String CONNECTED = "entire-connect/connected?context=&credential=entire";
    private static final String SLUG = ReceiptVerifierTest.SLUG;
    private static final String INSTALLATION = "ins_01ABC";
    private static final String HANDLE = "3f1c9a52-7d0e-4b8a-9c61-2e5b8f0d4a17";

    private JenkinsRule r;
    private KeyPair core;
    private Ed25519KeyPair pair;
    private HttpServer entire;
    private String entireUrl;
    private String connectUrl;
    private volatile int status;
    private volatile String response;
    private volatile Map<String, String> responseHeaders;
    private volatile int repositoriesStatus;
    private volatile String received;
    private volatile String token;

    @BeforeEach
    void setUp(JenkinsRule r) throws Exception {
        this.r = r;
        entire = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        entire.createContext("/", this::handle);
        entire.start();
        entireUrl = "http://127.0.0.1:" + entire.getAddress().getPort();
        System.setProperty(EntireConnectAction.WEB_APP_PROPERTY, entireUrl + "/");
        connectUrl = entireUrl + "/plugin-templates/jenkins/connect?connect_handle=" + HANDLE;

        core = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        EntireConnectAction action = ExtensionList.lookupSingleton(EntireConnectAction.class);
        action.trustedCore = entireUrl::equals;
        action.keys = (issuer, kid) ->
                entireUrl.equals(issuer) && ReceiptVerifierTest.KID.equals(kid) ? core.getPublic() : null;
        JenkinsLocationConfiguration.get().setUrl("https://jenkins.example.com/ci/");
        pair = Ed25519KeyPair.generate();
        SystemCredentialsProvider.getInstance().getCredentials().add(credentials("entire", pair));
        SystemCredentialsProvider.getInstance().save();

        status = 201;
        response = new JSONObject()
                .element("connect_handle", HANDLE)
                .element("connect_url", connectUrl)
                .toString();
        responseHeaders = Map.of();
        repositoriesStatus = 200;
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(EntireConnectAction.WEB_APP_PROPERTY);
        entire.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        if (path.endsWith("/connect/handles")) {
            received = exchange.getRequestMethod() + " " + path + " "
                    + exchange.getRequestHeaders().getFirst("Content-Type");
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            token = JSONObject.fromObject(body).optString("connect_token", null);
            responseHeaders.forEach(exchange.getResponseHeaders()::set);
            send(exchange, status, "application/json", response);
        } else if (path.endsWith("/installations/" + INSTALLATION + "/access-tokens")) {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if ("repo_1".equals(JSONObject.fromObject(body).optString("repository_id"))) {
                send(exchange, 201, "application/json", """
                        {"token": "tok_1", "username": "x-access-token", "expires_at": "2099-01-01T00:00:00Z"}
                        """);
            } else {
                send(exchange, 404, "application/problem+json", "{\"code\": \"not_found\"}");
            }
        } else if (path.endsWith("/installations/" + INSTALLATION + "/repositories")) {
            send(
                    exchange,
                    repositoriesStatus,
                    "application/json",
                    "{\"repositories\": [{\"id\": \"repo_1\", \"full_name\": \"acme/app\"}]}");
        } else {
            send(exchange, 200, "text/plain", "Entire " + path);
        }
    }

    private static void send(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Test
    void reconnectsAnExistingCredential() throws Exception {
        try (JenkinsRule.WebClient wc = webClient()) {
            HtmlPage page = wc.goTo(PAGE);
            assertThat(page.getElementById("entire-continue"), nullValue());

            HtmlPage handoff = prepare(wc, page, true, Map.of(), "continue");
            assertThat(handoff.getElementById("entire-continue").getAttribute("href"), is(connectUrl));
            String first = token;
            assertThat(received, is("POST /api/v1/plugin-templates/jenkins/connect/handles application/json"));
            JSONObject claims = json(first.split("\\.")[1]);
            assertThat(claims.getString("template"), is("jenkins"));
            assertThat(claims.getString("base_url"), is("https://jenkins.example.com/ci"));
            assertThat(claims.getBoolean("webhooks"), is(true));
            assertThat(key(first), not(rawKey(pair)));
            assertThat(wc.goTo(PAGE).getElementById("entire-continue").getAttribute("href"), is(connectUrl));

            try (JenkinsRule.WebClient other = webClient()) {
                assertThat(
                        failure(other, callback(receipt(state(first)), state(first))),
                        containsString("did not start in this browser"));
            }
            assertThat(find("entire").getPluginSlug(), nullValue());
            assertThat(find("entire").getPublicKey(), is(pair.getPublicKey()));

            String second = start(wc, wc.goTo(PAGE), Map.of());
            assertThat(key(second), not(key(first)));
            HtmlPage connected = wc.goTo(callback(receipt(state(second)), state(second)));
            assertThat(
                    connected.getElementById("entire-connection").getTextContent(),
                    containsString("connected the credential entire again"));
            assertThat(rawKey(find("entire").getPublicKey()), is(key(second)));

            wc.goTo(callback(receipt(state(first)), state(first)));
            assertThat(rawKey(find("entire").getPublicKey()), is(key(first)));
            assertThat(wc.goTo(PAGE).getElementById("entire-continue"), nullValue());
            assertThat(
                    failure(wc, callback(receipt(state(first)), state(first))),
                    containsString("did not start in this browser"));
            EntirePluginCredentials saved = find("entire");
            assertThat(saved.getPluginSlug(), is(SLUG));
            assertThat(saved.getInstallationId(), is(INSTALLATION));
            assertThat(saved.getCoreUrl(), is(entireUrl));
            assertThat(saved.getDescription(), is("Entire"));

            String third = start(wc, wc.goTo(PAGE), Map.of());
            assertThat(failure(wc, callback(receipt("other"), state(third))), containsString("different connection"));
            assertThat(rawKey(find("entire").getPublicKey()), is(key(first)));

            page = wc.goTo(PAGE);
            status = 400;
            response = "{\"error\": \"connect_token is not a JWT\"}";
            assertThat(startFailure(wc, page, Map.of()), containsString("HTTP 400: connect_token is not a JWT."));

            status = 429;
            response = "{\"error\": \"Too many connect requests.\"}";
            responseHeaders = Map.of("Retry-After", "60");
            assertThat(
                    startFailure(wc, page, Map.of()),
                    containsString("HTTP 429: Too many connect requests. Try again in 60 seconds."));

            status = 503;
            response = "<html>Service Unavailable</html>";
            responseHeaders = Map.of();
            assertThat(startFailure(wc, page, Map.of()), containsString("Entire answered HTTP 503."));

            status = 201;
            response = "{\"connect_url\": \"javascript:alert(1)\"}";
            assertThat(startFailure(wc, page, Map.of()), containsString("Could not start the connection with Entire"));

            entire.stop(0);
            assertThat(startFailure(wc, page, Map.of()), containsString("Could not start the connection with Entire"));
        }
    }

    @Test
    void connectsNewCredentials() throws Exception {
        String manage = entireUrl + "/gh/acme/-/settings/plugins/" + SLUG + "/installed";
        Folder team = r.jenkins.createProject(Folder.class, "team");
        try (JenkinsRule.WebClient wc = webClient()) {
            HtmlPage page = wc.goTo(NEW);
            assertThat(page.getElementById("entire-other-credentials").getTextContent(), containsString("entire"));

            String cancelled = start(wc, page, Map.of());
            assertThat(
                    failure(wc, "entire-connect/callback?error=access_denied&state=" + encode(state(cancelled))),
                    containsString("cancelled"));
            assertThat(credentialCount(), is(1));

            String link = start(wc, wc.goTo(NEW), Map.of());
            assertThat(credentialCount(), is(1));
            String receipt = receipt(
                    state(link),
                    c -> c.element("project_name", "Acme Web")
                            .element("forge", "github")
                            .element("manage_url", manage));
            HtmlPage connected = wc.goTo(callback(receipt, state(link)));
            assertThat(connected.getUrl().toString(), containsString("/entire-connect/connected?"));
            assertThat(
                    connected.getElementById("entire-connection").getTextContent(),
                    containsString("created the credential entire-acme-web."));
            assertThat(connected.getElementById("entire-repositories").getTextContent(), containsString("acme/app"));
            HtmlPage update = wc.goTo("credentials/store/system/domain/_/credential/entire-acme-web/updateDialog");
            assertThat(update.<DomElement>querySelector("a.entire-manage").getAttribute("href"), is(manage));
            EntirePluginCredentials created = find("entire-acme-web");
            assertThat(created.getDescription(), is("Entire: Acme Web (GitHub)"));
            assertThat(created.getManageUrl(), is(manage));
            assertThat(created.getScope(), is(CredentialsScope.GLOBAL));
            assertThat(created.getPluginSlug(), is(SLUG));
            assertThat(created.getInstallationId(), is(INSTALLATION));
            assertThat(created.getCoreUrl(), is(entireUrl));
            assertThat(rawKey(created.getPublicKey()), is(key(link)));
            assertThat(find("entire").getPublicKey(), is(pair.getPublicKey()));

            SystemCredentialsProvider.getInstance()
                    .getCredentials()
                    .add(credentials("entire-acme", Ed25519KeyPair.generate()));
            link = start(wc, wc.goTo(NEW), Map.of());
            connected = wc.goTo(callback(
                    receipt(state(link), c -> c.element("project_name", "acme").element("forge", "entire")),
                    state(link)));
            HtmlForm folderForm = connected.getFormByName("entire-create-folder");
            assertThat(
                    wc.getPage(post(connected, folderForm, fields(folderForm)))
                            .getUrl()
                            .toString(),
                    endsWith("/job/entire-acme-2/"));
            assertThat(
                    wc.getPage(post(connected, folderForm, fields(folderForm)))
                            .getUrl()
                            .toString(),
                    endsWith("/job/entire-acme-2-2/"));

            link = start(wc, wc.goTo(NEW), Map.of());
            connected = wc.goTo(callback(receipt(state(link)), state(link)));
            HtmlForm pipelineForm = connected.getFormByName("entire-create-pipeline");
            assertThat(
                    wc.getPage(post(connected, pipelineForm, fields(pipelineForm)))
                            .getUrl()
                            .toString(),
                    endsWith("/job/app/"));
            assertThat(
                    wc.getPage(post(connected, pipelineForm, fields(pipelineForm)))
                            .getUrl()
                            .toString(),
                    endsWith("/job/app-2/"));
            List<NameValuePair> otherRepository = fields(pipelineForm);
            otherRepository.removeIf(p -> p.getName().equals("repository"));
            otherRepository.add(new NameValuePair("repository", "repo_other"));
            wc.setThrowExceptionOnFailingStatusCode(false);
            assertThat(
                    wc.getPage(post(connected, pipelineForm, otherRepository))
                            .getWebResponse()
                            .getContentAsString(),
                    containsString("no repository repo_other"));
            wc.setThrowExceptionOnFailingStatusCode(true);

            repositoriesStatus = 500;
            link = start(wc, wc.goTo(NEW), Map.of());
            connected = wc.goTo(
                    callback(receipt(state(link), c -> c.element("project_name", " Ünïcode/Team.Two  ")), state(link)));
            assertThat(connected.getElementById("entire-repositories-problem"), notNullValue());
            assertThat(connected.getElementById("entire-repositories"), nullValue());
            repositoriesStatus = 200;

            link = start(wc, wc.goTo(NEW), Map.of());
            wc.goTo(callback(receipt(state(link), c -> c.element("project_name", "日本")), state(link)));

            link = start(wc, wc.goTo(NEW + "team"), Map.of());
            wc.goTo(callback(receipt(state(link)), state(link)));

            JenkinsLocationConfiguration.get().setUrl("http://jenkins.corp:8080/");
            page = wc.goTo(NEW);
            assertThat(page.getElementById("entire-webhooks"), nullValue());
            HtmlPage prepared = prepare(wc, page, true, Map.of(), "");
            assertThat(prepared.getElementById("entire-continue").getAttribute("target"), is("_blank"));
            JSONObject claims = json(token.split("\\.")[1]);
            assertThat(claims.getString("base_url"), is("http://jenkins.corp:8080"));
            assertThat(claims.getBoolean("webhooks"), is(false));
            HtmlForm paste = prepared.getFormByName("entire-paste");
            List<NameValuePair> params = fields(paste);
            params.add(new NameValuePair("receipt", receipt(claims.getString("state"))));
            HtmlPage pasted = wc.getPage(post(prepared, paste, params));
            assertThat(pasted.getElementById("entire-connection").getTextContent(), containsString("entire-4"));
        }
        assertThat(find("entire").getPluginSlug(), nullValue());
        assertThat(find("entire").getInstallationId(), nullValue());
        assertThat(find("entire-acme").getPluginSlug(), nullValue());
        assertThat(find("entire-acme-2").getDescription(), is("Entire: acme"));
        assertThat(find("entire-2").getDescription(), is("Entire"));
        assertThat(find("entire-unicode-team.two").getInstallationId(), is(INSTALLATION));
        assertThat(find("entire-3").getDescription(), is("Entire: 日本"));
        assertThat(find("entire-4").getInstallationId(), is(INSTALLATION));

        OrganizationFolder folder = r.jenkins.getItemByFullName("entire-acme-2", OrganizationFolder.class);
        assertThat(folder.getNavigators().get(0), instanceOf(EntireSCMNavigator.class));
        assertThat(((EntireSCMNavigator) folder.getNavigators().get(0)).getCredentialsId(), is("entire-acme-2"));

        WorkflowMultiBranchProject project = r.jenkins.getItemByFullName("app", WorkflowMultiBranchProject.class);
        EntireSCMSource source = (EntireSCMSource) project.getSCMSources().get(0);
        assertThat(source.getRepositoryId(), is("repo_1"));
        assertThat(source.getCredentialsId(), is("entire-2"));

        EntirePluginCredentials inFolder = (EntirePluginCredentials)
                folderStore(team).getCredentials(Domain.global()).get(0);
        assertThat(inFolder.getId(), is("entire"));
        assertThat(inFolder.getInstallationId(), is(INSTALLATION));
    }

    @Test
    void linksToConnectAndChecksTheJenkinsUrlAndPermissions() throws Exception {
        Folder folder = r.jenkins.createProject(Folder.class, "team");
        try (JenkinsRule.WebClient wc = webClient()) {
            HtmlPage manage = wc.goTo("manage/");
            assertThat(manage.querySelector("a[href='entire-connect']"), notNullValue());
            assertThat(wc.goTo("manage/entire-connect/").getFormByName("entire-connect"), notNullValue());

            HtmlPage team = wc.getPage(folder);
            assertThat(team.querySelector("a[href$='/job/team/entire-connect']"), notNullValue());
            assertThat(wc.goTo("job/team/entire-connect").getUrl().toString(), endsWith("/" + NEW + "team"));

            HtmlPage update = wc.goTo("credentials/store/system/domain/_/credential/entire/updateDialog");
            assertThat(update.<DomElement>querySelector("a.entire-connect").getAttribute("href"), endsWith("/" + PAGE));

            HtmlPage create = wc.goTo(
                    "credentials/store/system/domain/_/dialog2?kind=" + EntirePluginCredentials.class.getName());
            assertThat(create.querySelector("a.entire-connect"), nullValue());
            assertThat(
                    create.<DomElement>querySelector("a.entire-new-connection").getAttribute("href"),
                    endsWith("/" + NEW));
        }

        try (JenkinsRule.WebClient wc = r.createWebClient()) {
            HtmlPage page = wc.goTo(NEW);
            HtmlForm form = page.getFormByName("entire-connect");
            form.<DomElement>querySelector("button[type=submit]").click();
            wc.waitForBackgroundJavaScript(5000);
            assertThat(wc.getCurrentWindow().getEnclosedPage().getUrl().toString(), is(connectUrl));
        }

        try (JenkinsRule.WebClient wc = webClient()) {
            assertThat(wc.goTo(NEW).getElementById("entire-browsing-elsewhere"), notNullValue());

            JenkinsLocationConfiguration.get().setUrl(r.getURL().toString());
            HtmlPage page = wc.goTo(NEW);
            assertThat(page.getElementById("entire-browsing-elsewhere"), nullValue());
            assertThat(page.getElementById("entire-loopback"), notNullValue());
            assertThat(page.getElementsByName("entire-paste").isEmpty(), is(true));

            JenkinsLocationConfiguration.get().setUrl(null);
            page = wc.goTo(NEW);
            assertThat(page.getElementById("entire-base-url-problem").getTextContent(), containsString("its own URL"));
            assertThat(page.getElementsByName("entire-connect").isEmpty(), is(true));
            HtmlForm form = page.getFormByName("entire-jenkins-url");
            HtmlPage after = wc.getPage(post(page, form, fields(form)));
            assertThat(after.getFormByName("entire-connect"), notNullValue());
            assertThat(
                    JenkinsLocationConfiguration.get().getUrl(), is(r.getURL().toString()));
        }

        r.jenkins.setSecurityRealm(r.createDummySecurityRealm());
        r.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ)
                .everywhere()
                .to("reader", "viewer", "creator", "updater")
                .grant(CredentialsProvider.VIEW)
                .everywhere()
                .to("viewer")
                .grant(CredentialsProvider.VIEW, CredentialsProvider.CREATE)
                .everywhere()
                .to("creator")
                .grant(CredentialsProvider.VIEW, CredentialsProvider.UPDATE)
                .everywhere()
                .to("updater"));
        try (JenkinsRule.WebClient wc = webClient().login("reader")) {
            wc.setThrowExceptionOnFailingStatusCode(false);
            assertThat(wc.goTo(NEW).getWebResponse().getStatusCode(), is(403));
            assertThat(wc.goTo(PAGE).getWebResponse().getStatusCode(), is(403));
        }
        try (JenkinsRule.WebClient wc = webClient().login("viewer")) {
            wc.setThrowExceptionOnFailingStatusCode(false);
            assertThat(wc.goTo(CONNECTED).getWebResponse().getStatusCode(), is(403));
        }
        try (JenkinsRule.WebClient wc = webClient().login("creator")) {
            assertThat(wc.goTo(NEW).getFormByName("entire-connect"), notNullValue());
            assertThat(wc.goTo(CONNECTED).getElementById("entire-connection"), notNullValue());
            wc.setThrowExceptionOnFailingStatusCode(false);
            assertThat(wc.goTo(PAGE).getWebResponse().getStatusCode(), is(403));
        }
        try (JenkinsRule.WebClient wc = webClient().login("updater")) {
            assertThat(wc.goTo(PAGE).getFormByName("entire-connect"), notNullValue());
            wc.setThrowExceptionOnFailingStatusCode(false);
            assertThat(wc.goTo(NEW).getWebResponse().getStatusCode(), is(403));
        }
    }

    private JenkinsRule.WebClient webClient() {
        JenkinsRule.WebClient wc = r.createWebClient();
        wc.getOptions().setJavaScriptEnabled(false);
        return wc;
    }

    /** Starts a connection and returns the connect token Jenkins gave Entire. */
    private String start(JenkinsRule.WebClient wc, HtmlPage page, Map<String, String> fields) throws Exception {
        HtmlPage handoff = prepare(wc, page, true, fields, "continue");
        assertThat(handoff.getElementById("entire-continue").getAttribute("href"), is(connectUrl));
        return token;
    }

    private HtmlPage prepare(
            JenkinsRule.WebClient wc, HtmlPage page, boolean webhooks, Map<String, String> fields, String action)
            throws Exception {
        Page response = submitConnect(wc, page, webhooks, fields);
        assertThat(response.getWebResponse().getStatusCode(), is(302));
        String location = response.getWebResponse().getResponseHeaderValue("Location");
        assertThat(location, startsWith(r.contextPath + "/entire-connect/" + action + "?context="));
        return wc.getPage(page.getFullyQualifiedUrl(location));
    }

    private static String startFailure(JenkinsRule.WebClient wc, HtmlPage page, Map<String, String> fields)
            throws Exception {
        Page response = submitConnect(wc, page, true, fields);
        assertThat(response.getWebResponse().getStatusCode(), not(302));
        return response.getWebResponse().getContentAsString();
    }

    private static Page submitConnect(
            JenkinsRule.WebClient wc, HtmlPage page, boolean webhooks, Map<String, String> overrides) throws Exception {
        HtmlForm form = page.getFormByName("entire-connect");
        List<NameValuePair> params = new ArrayList<>();
        for (NameValuePair field : fields(form)) {
            if (!overrides.containsKey(field.getName())) {
                params.add(field);
            }
        }
        overrides.forEach((name, value) -> params.add(new NameValuePair(name, value)));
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

    /** The form's hidden and text fields, which is all these forms have besides the webhooks checkbox. */
    private static List<NameValuePair> fields(HtmlForm form) {
        List<NameValuePair> params = new ArrayList<>();
        for (DomElement element : form.getElementsByTagName("input")) {
            if (element instanceof HtmlInput input
                    && ("hidden".equals(input.getTypeAttribute()) || "text".equals(input.getTypeAttribute()))) {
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
        return receipt(state, c -> {});
    }

    private String receipt(String state, Consumer<JSONObject> customize) {
        JSONObject claims = ReceiptVerifierTest.claims(Instant.now(), SLUG, INSTALLATION, state)
                .element("iss", entireUrl);
        customize.accept(claims);
        return Jws.signEd25519(core.getPrivate(), ReceiptVerifierTest.header(), claims);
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

    private static int credentialCount() {
        return SystemCredentialsProvider.getInstance().getCredentials().stream()
                .filter(EntirePluginCredentials.class::isInstance)
                .toList()
                .size();
    }

    private static EntirePluginCredentials find(String id) {
        return SystemCredentialsProvider.getInstance().getCredentials().stream()
                .filter(EntirePluginCredentials.class::isInstance)
                .map(EntirePluginCredentials.class::cast)
                .filter(c -> c.getId().equals(id))
                .findFirst()
                .orElse(null);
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
