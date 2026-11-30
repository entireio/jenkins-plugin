package io.jenkins.plugins.entire.api;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EntireClientRepositoryApiTest {
    private static final String TOKENS = "/api/v1/plugins/jenkins-acme/installations/ins_01ABC/access-tokens";

    private final List<String> requests = new ArrayList<>();
    private HttpServer server;
    private EntireClient client;
    private Repository repository;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        client = new EntireClient(
                URI.create(base),
                "jenkins-acme",
                "ins_01ABC",
                KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate(),
                HttpClient.newHttpClient(),
                Clock.fixed(Instant.parse("2026-11-27T00:00:00Z"), ZoneOffset.UTC));
        repository = new Repository("repo_01M3", "acme/api", "/et/acme/api", null, null, base + "/");
        server.createContext(TOKENS, exchange -> send(exchange, 201, """
                {"token": "tok_1", "username": "x-access-token", "expires_at": "2026-11-27T01:00:00Z",
                 "permissions": {"contents": "read"}}
                """));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void listsChangesAcrossPagesWithARepositoryToken() throws Exception {
        server.createContext("/api/v1/repos/repo_01M3/changes", exchange -> {
            record(exchange);
            String query = exchange.getRequestURI().getRawQuery();
            if (query.contains("cursor=")) {
                send(exchange, 200, """
                        {"items": [{"id": "t2", "number": 2, "title": "Second", "status": "draft",
                          "branch": "second", "base": "main"}], "total_count": 2}
                        """);
            } else {
                send(exchange, 200, """
                        {"items": [{"id": "t1", "number": 1, "title": "First", "status": "open",
                          "branch": "first", "base": "main", "url": "https://entire.io/t/1"}],
                         "next_cursor": "c 2", "total_count": 2}
                        """);
            }
        });

        List<Change> changes = client.listChanges(repository, List.of("open", "draft"));

        assertThat(
                changes,
                contains(
                        new Change("t1", 1, "First", "open", "first", "main", "https://entire.io/t/1"),
                        new Change("t2", 2, "Second", "draft", "second", "main", null)));
        assertThat(
                requests,
                contains(
                        "Bearer tok_1 per_page=100&status=open%2Cdraft",
                        "Bearer tok_1 per_page=100&status=open%2Cdraft&cursor=c%202"));
    }

    @Test
    void listsBranchesAcrossPages() throws Exception {
        server.createContext("/api/v1/git/repos/repo_01M3/branches", exchange -> {
            record(exchange);
            if (exchange.getRequestURI().getRawQuery().contains("pageToken=")) {
                send(exchange, 200, """
                        {"branches": [{"name": "main", "commitSHA": "2222"}]}
                        """);
            } else {
                send(exchange, 200, """
                        {"branches": [{"name": "feature/1.0", "commitSHA": "1111"}], "nextPageToken": "p 2"}
                        """);
            }
        });

        List<Branch> branches = client.listBranches(repository, null);

        assertThat(branches, contains(new Branch("feature/1.0", "1111"), new Branch("main", "2222")));
        assertThat(requests, contains("Bearer tok_1 pageSize=500", "Bearer tok_1 pageSize=500&pageToken=p%202"));
    }

    @Test
    void filtersBranchesByRegex() throws Exception {
        server.createContext("/api/v1/git/repos/repo_01M3/branches", exchange -> {
            record(exchange);
            send(exchange, 200, "{\"branches\": null}");
        });

        assertThat(client.listBranches(repository, "feature/1\\.0"), hasSize(0));
        assertThat(requests, contains("Bearer tok_1 pageSize=500&regex=feature%2F1%5C.0"));
    }

    @Test
    void listsADirectory() throws Exception {
        server.createContext("/api/v1/repos/repo_01M3/tree", exchange -> {
            record(exchange);
            send(exchange, 200, """
                    {"sha": "abc", "truncated": false, "entries": [
                      {"path": "Jenkinsfile", "type": "blob", "mode": "100644", "sha": "1", "size": 3},
                      {"path": "ci", "type": "tree", "mode": "040000", "sha": "2", "size": 0}]}
                    """);
        });

        Optional<List<TreeEntry>> root = client.tree(repository, "main", "");
        Optional<List<TreeEntry>> ci = client.tree(repository, "0123abcd", "ci/sub dir");

        assertThat(root.orElseThrow(), hasSize(2));
        assertThat(root.orElseThrow().get(1), is(new TreeEntry("ci", "tree", "040000")));
        assertThat(ci.isPresent(), is(true));
        assertThat(requests, contains("Bearer tok_1 ref=main", "Bearer tok_1 ref=0123abcd&path=ci%2Fsub%20dir"));
    }

    @Test
    void reportsAMissingPathAsEmpty() throws Exception {
        server.createContext(
                "/api/v1/repos/repo_01M3/tree",
                exchange -> send(
                        exchange,
                        404,
                        "{\"type\": \"https://entire.com/errors/git-read/path-not-found\", \"title\": \"Not Found\"}"));

        assertThat(client.tree(repository, "main", "missing").isPresent(), is(false));
    }

    @Test
    void reportsAnUnknownRef() {
        server.createContext(
                "/api/v1/repos/repo_01M3/tree",
                exchange -> send(
                        exchange,
                        404,
                        "{\"type\": \"https://entire.com/errors/git-read/ref-not-found\", \"title\": \"Not Found\"}"));

        EntireApiException e = assertThrows(EntireApiException.class, () -> client.tree(repository, "nope", ""));
        assertThat(e.getStatus(), is(404));
    }

    @Test
    void needsAProcessingPrimary() {
        Repository provisioning = new Repository("repo_01M4", "acme/web", null, null, null, null);

        assertThrows(IOException.class, () -> client.listChanges(provisioning, List.of()));
    }

    private void record(HttpExchange exchange) {
        requests.add(exchange.getRequestHeaders().getFirst("Authorization") + " "
                + exchange.getRequestURI().getRawQuery());
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
