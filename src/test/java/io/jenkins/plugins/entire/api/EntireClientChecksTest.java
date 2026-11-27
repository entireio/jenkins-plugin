package io.jenkins.plugins.entire.api;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.sf.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EntireClientChecksTest {
    private static final String SLUG = "jenkins-acme";
    private static final String INSTALLATION = "ins_01ABC";
    private static final String TOKENS =
            "/api/v1/plugins/" + SLUG + "/installations/" + INSTALLATION + "/access-tokens";
    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String CHECK_RUNS = "/api/v1/repos/repo_01M3/commits/" + SHA + "/check-runs";

    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private String origin;
    private EntireClient client;

    private record Request(String path, String authorization, String contentType, String body) {}

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
        client = new EntireClient(
                URI.create(origin),
                SLUG,
                INSTALLATION,
                KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate(),
                HttpClient.newHttpClient(),
                Clock.fixed(Instant.parse("2026-11-27T00:00:00Z"), ZoneOffset.UTC));
        respond(
                TOKENS,
                201,
                "{\"token\": \"tok_checks\", \"username\": \"x-access-token\", "
                        + "\"expires_at\": \"2026-11-27T01:00:00Z\", \"permissions\": {\"checks\": \"write\"}}");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void writesCheckRunsAtTheRepositoryRegionWithAChecksToken() throws Exception {
        respond(CHECK_RUNS, 200, """
                {"check_suite": {"id": "cs_1", "key": "ci", "external_id": "ci#1"},
                 "results": [{"outcome": "created",
                   "check_run": {"id": "cr_1", "key": "lint", "status": "completed", "conclusion": "success"}}]}
                """);
        JSONObject request = JSONObject.fromObject("{\"branch\": \"main\", \"check_suite\": {\"key\": \"ci\"}}");

        JSONObject result = client.writeCheckRuns(repository(origin + "/"), SHA, request);

        assertThat(result.getJSONArray("results").getJSONObject(0).getString("outcome"), is("created"));
        assertThat(requests, hasSize(2));
        assertThat(
                JSONObject.fromObject(requests.get(0).body()).getJSONObject("permissions"),
                is(JSONObject.fromObject("{\"checks\": \"write\"}")));
        Request write = requests.get(1);
        assertThat(write.path(), is(CHECK_RUNS));
        assertThat(write.authorization(), is("Bearer tok_checks"));
        assertThat(write.contentType(), is("application/json"));
        assertThat(JSONObject.fromObject(write.body()), is(request));
    }

    @Test
    void reportsRefusedWrites() {
        server.createContext(CHECK_RUNS, exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/problem+json");
            send(exchange, 409, "{\"code\": \"wrong_cell\", \"detail\": \"Repository moved\"}");
        });

        EntireApiException e = assertThrows(
                EntireApiException.class,
                () -> client.writeCheckRuns(repository(origin), SHA, new JSONObject().element("branch", "main")));

        assertThat(e.getStatus(), is(409));
        assertThat(e.getCode(), is("wrong_cell"));
    }

    @Test
    void refusesARepositoryWithoutAProcessingPrimary() {
        IOException e =
                assertThrows(IOException.class, () -> client.writeCheckRuns(repository(null), SHA, new JSONObject()));

        assertThat(e.getMessage(), containsString("no processing primary"));
        assertThat(requests, empty());
    }

    private static Repository repository(String apiBaseUrl) {
        return new Repository("repo_01M3", "acme/api", "/et/acme/api", null, null, apiBaseUrl);
    }

    private void respond(String path, int status, String body) {
        server.createContext(path, exchange -> {
            requests.add(new Request(
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            send(exchange, status, body);
        });
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
