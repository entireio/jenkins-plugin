package io.jenkins.plugins.entire.api;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import net.sf.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EntireClientTest {
    private static final String SLUG = "jenkins-acme";
    private static final String INSTALLATION = "ins_01ABC";
    private static final String BASE = "/api/v1/plugins/" + SLUG + "/installations/" + INSTALLATION;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-27T00:00:00Z"));
    private final List<Request> requests = new ArrayList<>();
    private KeyPair keys;
    private HttpServer server;
    private URI core;
    private EntireClient client;

    private record Request(String method, String path, JSONObject jwtHeader, JSONObject claims, String body) {}

    @BeforeEach
    void start() throws Exception {
        keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        core = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        client = new EntireClient(
                URI.create(core + "/"), SLUG, INSTALLATION, keys.getPrivate(), HttpClient.newHttpClient(), clock);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void signsRequestsWithAPluginJwt() throws Exception {
        respond(BASE + "/repositories", 200, "{\"repositories\": [], \"next_cursor\": null}");

        client.listRepositories();

        Request request = requests.get(0);
        assertThat(request.jwtHeader().getString("alg"), is("EdDSA"));
        JSONObject claims = request.claims();
        assertThat(claims.getString("iss"), is("urn:entire:plugin:" + SLUG));
        assertThat(claims.getString("aud"), is(core + "/api/authz/sts"));
        assertThat(claims.getString("plugin_id"), is(SLUG));
        assertThat(claims.getString("installation_id"), is(INSTALLATION));
        long now = clock.instant().getEpochSecond();
        assertThat(claims.getLong("iat"), is(now - 30));
        assertThat(claims.getLong("exp") - claims.getLong("iat"), lessThanOrEqualTo(300L));
        assertThat(claims.getLong("exp") > now, is(true));
    }

    @Test
    void listsRepositoriesWithTheirPrimaryApiBaseUrl() throws Exception {
        respond(BASE + "/repositories", 200, """
                {"repositories": [{
                  "id": "repo_01M3",
                  "full_name": "acme/api",
                  "path": "/et/acme/api",
                  "clone_url": "https://aws-us-east-2.entire.io/et/acme/api.git",
                  "entire_clone_url": "entire://aws-us-east-2.entire.io/et/acme/api",
                  "placements": [
                    {"region": "eu-west-1", "role": "mirror"},
                    {"region": "us-east-2", "role": "processing_primary", "api_base_url": "https://api.us.entire.io"}
                  ]
                }, {
                  "id": "repo_01M4",
                  "full_name": "acme/web",
                  "clone_url": "https://aws-us-east-2.entire.io/et/acme/web.git",
                  "placements": []
                }], "next_cursor": null}
                """);

        List<Repository> repositories = client.listRepositories();

        assertThat(repositories, hasSize(2));
        assertThat(
                repositories.get(0),
                is(new Repository(
                        "repo_01M3",
                        "acme/api",
                        "/et/acme/api",
                        "https://aws-us-east-2.entire.io/et/acme/api.git",
                        "entire://aws-us-east-2.entire.io/et/acme/api",
                        "https://api.us.entire.io")));
        assertThat(repositories.get(1).path(), nullValue());
        assertThat(repositories.get(1).apiBaseUrl(), nullValue());
    }

    @Test
    void listsRepositoriesAcrossPages() throws Exception {
        List<String> queries = new ArrayList<>();
        server.createContext(BASE + "/repositories", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            queries.add(query);
            send(
                    exchange,
                    200,
                    query.contains("cursor=")
                            ? "{\"repositories\": [{\"id\": \"repo_2\"}]}"
                            : "{\"repositories\": [{\"id\": \"repo_1\"}], \"next_cursor\": \"c 2\"}");
        });

        List<Repository> repositories = client.listRepositories();

        assertThat(repositories.stream().map(Repository::id).toList(), is(List.of("repo_1", "repo_2")));
        assertThat(queries, is(List.of("per_page=100", "per_page=100&cursor=c%202")));
    }

    @Test
    void restartsTheRepositoryListingWhenTheInstallationChanges() throws Exception {
        List<String> queries = new ArrayList<>();
        server.createContext(BASE + "/repositories", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            queries.add(query);
            if (query.contains("cursor=")) {
                if (queries.size() == 2) {
                    send(exchange, 409, "{\"code\": \"conflict\"}");
                } else {
                    send(exchange, 200, "{\"repositories\": [{\"id\": \"repo_2\"}]}");
                }
            } else {
                send(exchange, 200, "{\"repositories\": [{\"id\": \"repo_1\"}], \"next_cursor\": \"c2\"}");
            }
        });

        List<Repository> repositories = client.listRepositories();

        assertThat(repositories.stream().map(Repository::id).toList(), is(List.of("repo_1", "repo_2")));
        assertThat(
                queries,
                is(List.of("per_page=100", "per_page=100&cursor=c2", "per_page=100", "per_page=100&cursor=c2")));
    }

    @Test
    void givesUpListingRepositoriesAfterRepeatedConflicts() {
        List<String> queries = new ArrayList<>();
        server.createContext(BASE + "/repositories", exchange -> {
            queries.add(exchange.getRequestURI().getRawQuery());
            send(exchange, 409, "{\"code\": \"conflict\"}");
        });

        EntireApiException e = assertThrows(EntireApiException.class, () -> client.listRepositories());

        assertThat(e.getStatus(), is(409));
        assertThat(queries, hasSize(3));
    }

    @Test
    void looksUpOneRepositoryWithATokenScopedToIt() throws Exception {
        respond(BASE + "/access-tokens", 201, token("2026-11-27T00:45:00Z"));
        List<String> listings = new ArrayList<>();
        server.createContext(BASE + "/repositories", exchange -> {
            listings.add(exchange.getRequestURI().getRawQuery() + " "
                    + exchange.getRequestHeaders().getFirst("Authorization"));
            send(exchange, 200, """
                    {"repositories": [{"id": "repo_01M3", "full_name": "acme/api",
                      "placements": [{"role": "processing_primary", "api_base_url": "https://api.example"}]}],
                     "next_cursor": null}
                    """);
        });

        Repository repository = client.repository("repo_01M3").orElseThrow();

        assertThat(repository.fullName(), is("acme/api"));
        assertThat(repository.apiBaseUrl(), is("https://api.example"));
        assertThat(listings, is(List.of("null Bearer tok_1")));
        JSONObject mint = JSONObject.fromObject(requests.get(0).body());
        assertThat(mint.getString("repository_id"), is("repo_01M3"));
        assertThat(mint.getJSONObject("permissions"), is(JSONObject.fromObject("{\"contents\": \"read\"}")));
    }

    @Test
    void findsNoRepositoryTheInstallationDoesNotCover() throws Exception {
        respond(
                BASE + "/access-tokens",
                404,
                "{\"code\": \"not_found\", \"detail\": \"the repository is not part of this installation\"}");

        assertThat(client.repository("repo_other").isPresent(), is(false));
    }

    @Test
    void findsNoRepositoryThatLeftTheInstallationSinceItsTokenWasMinted() throws Exception {
        respond(BASE + "/access-tokens", 201, token("2026-11-27T00:45:00Z"));
        server.createContext(
                BASE + "/repositories",
                exchange -> send(exchange, 200, "{\"repositories\": [], \"next_cursor\": null}"));

        assertThat(client.repository("repo_01M3").isPresent(), is(false));
    }

    @Test
    void mintsARepositoryScopedToken() throws Exception {
        respond(BASE + "/access-tokens", 201, token("2026-11-27T00:45:00Z"));

        AccessToken token = client.accessToken("repo_01M3", Map.of("contents", "read"));

        assertThat(token.token(), is("tok_1"));
        assertThat(token.username(), is("x-access-token"));
        assertThat(token.expiresAt(), is(Instant.parse("2026-11-27T00:45:00Z")));
        assertThat(token.permissions(), is(Map.of("contents", "read", "installations", "read")));
        assertThat(token.toString(), not(containsString("tok_1")));
        JSONObject body = JSONObject.fromObject(requests.get(0).body());
        assertThat(body.getString("repository_id"), is("repo_01M3"));
        assertThat(body.getJSONObject("permissions"), is(JSONObject.fromObject("{\"contents\": \"read\"}")));
    }

    @Test
    void reusesATokenUntilFiveMinutesBeforeExpiry() throws Exception {
        respond(BASE + "/access-tokens", 201, token("2026-11-27T00:45:00Z"));

        client.accessToken("repo_01M3", Map.of("contents", "read"));
        clock.advance(Duration.ofMinutes(39));
        client.accessToken("repo_01M3", Map.of("contents", "read"));
        assertThat(requests, hasSize(1));

        clock.advance(Duration.ofMinutes(1));
        client.accessToken("repo_01M3", Map.of("contents", "read"));
        assertThat(requests, hasSize(2));
    }

    @Test
    void remintsWhenTheCachedTokenExpiresBeforeTheCallersMinimum() throws Exception {
        respond(BASE + "/access-tokens", 201, token("2026-11-27T00:45:00Z"));

        client.accessToken("repo_01M3", Map.of("contents", "read"));
        clock.advance(Duration.ofMinutes(15));
        client.accessToken("repo_01M3", Map.of("contents", "read"), Duration.ofMinutes(30));
        assertThat(requests, hasSize(1));

        clock.advance(Duration.ofMinutes(1));
        client.accessToken("repo_01M3", Map.of("contents", "read"));
        assertThat(requests, hasSize(1));
        client.accessToken("repo_01M3", Map.of("contents", "read"), Duration.ofMinutes(30));
        assertThat(requests, hasSize(2));
    }

    @Test
    void refreshesShortLivedTokensHalfwayThrough() throws Exception {
        respond(BASE + "/access-tokens", 201, token("2026-11-27T00:08:00Z"));

        client.accessToken("repo_01M3", Map.of("contents", "read"));
        clock.advance(Duration.ofMinutes(3));
        client.accessToken("repo_01M3", Map.of("contents", "read"));
        assertThat(requests, hasSize(1));

        clock.advance(Duration.ofMinutes(1));
        client.accessToken("repo_01M3", Map.of("contents", "read"));
        assertThat(requests, hasSize(2));
    }

    @Test
    void cachesTokensPerRepositoryAndPermissions() throws Exception {
        respond(BASE + "/access-tokens", 201, token("2026-11-27T00:45:00Z"));

        client.accessToken("repo_01M3", Map.of("contents", "read"));
        client.accessToken("repo_01M4", Map.of("contents", "read"));
        client.accessToken("repo_01M3", Map.of("contents", "read", "checks", "write"));

        assertThat(requests, hasSize(3));
    }

    @Test
    void reportsProblemDocuments() {
        server.createContext(BASE + "/access-tokens", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/problem+json");
            exchange.getResponseHeaders().add("Retry-After", "17");
            send(exchange, 429, "{\"code\": \"rate_limited\", \"title\": \"Too many mints\"}");
        });

        EntireApiException e = assertThrows(
                EntireApiException.class, () -> client.accessToken("repo_01M3", Map.of("contents", "read")));

        assertThat(e.getStatus(), is(429));
        assertThat(e.getCode(), is("rate_limited"));
        assertThat(e.getRetryAfter().orElseThrow(), is(Duration.ofSeconds(17)));
        assertThat(e.getMessage(), is("Entire returned HTTP 429 rate_limited: Too many mints"));
    }

    @Test
    void reportsErrorsWithoutAProblemDocument() {
        server.createContext(BASE + "/repositories", exchange -> send(exchange, 503, "upstream unavailable"));

        EntireApiException e = assertThrows(EntireApiException.class, () -> client.listRepositories());

        assertThat(e.getStatus(), is(503));
        assertThat(e.getCode(), nullValue());
        assertThat(e.getRetryAfter().isPresent(), is(false));
    }

    private static String token(String expiresAt) {
        return "{\"token\": \"tok_1\", \"username\": \"x-access-token\", \"expires_at\": \"" + expiresAt
                + "\", \"permissions\": {\"contents\": \"read\", \"installations\": \"read\"}}";
    }

    private void respond(String path, int status, String body) {
        server.createContext(path, exchange -> {
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String jwt = exchange.getRequestHeaders().getFirst("Authorization").substring("Bearer ".length());
            String[] parts = jwt.split("\\.");
            if (!verifies(parts)) {
                send(exchange, 401, "{\"code\": \"unauthorized\"}");
                return;
            }
            requests.add(new Request(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    JSONObject.fromObject(decode(parts[0])),
                    JSONObject.fromObject(decode(parts[1])),
                    requestBody));
            send(exchange, status, body);
        });
    }

    private boolean verifies(String[] jwt) {
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(keys.getPublic());
            verifier.update((jwt[0] + "." + jwt[1]).getBytes(StandardCharsets.US_ASCII));
            return verifier.verify(Base64.getUrlDecoder().decode(jwt[2]));
        } catch (Exception e) {
            return false;
        }
    }

    private static String decode(String part) {
        return new String(Base64.getUrlDecoder().decode(part), StandardCharsets.UTF_8);
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }
}
