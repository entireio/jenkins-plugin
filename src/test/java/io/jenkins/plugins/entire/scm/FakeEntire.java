package io.jenkins.plugins.entire.scm;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.jenkins.plugins.entire.Ed25519KeyPair;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import net.sf.json.JSONArray;
import net.sf.json.JSONObject;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;

/** A fake Entire Core and repository API serving {@link SampleRepository} instances. */
final class FakeEntire implements AutoCloseable {
    static final String CREDENTIALS_ID = "entire";
    private static final String INSTALLATION = "/api/v1/plugins/jenkins-acme/installations/ins_01ABC/";

    private final HttpServer server;
    private final String base;
    private final Map<String, Entry> repositories = Collections.synchronizedMap(new LinkedHashMap<>());
    final List<String> mints = Collections.synchronizedList(new ArrayList<>());
    volatile Duration tokenLifetime = Duration.ofHours(1);
    final Ed25519KeyPair keyPair = Ed25519KeyPair.generate();

    private record Entry(String fullName, SampleRepository repository, JSONArray changes) {}

    FakeEntire() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext(INSTALLATION + "repositories", this::repositories);
        server.createContext(INSTALLATION + "access-tokens", this::mint);
        server.createContext("/api/v1/repos/", this::repositoryApi);
        server.createContext("/api/v1/git/repos/", this::repositoryApi);
        server.start();
    }

    static String token(String repositoryId) {
        return "tok_" + repositoryId;
    }

    void add(String id, String fullName, SampleRepository repository) {
        repositories.put(id, new Entry(fullName, repository, new JSONArray()));
    }

    void addChange(String repositoryId, long number, String branch, String base) {
        repositories
                .get(repositoryId)
                .changes()
                .add(new JSONObject()
                        .element("id", "trl_" + number)
                        .element("number", number)
                        .element("title", "Change " + number)
                        .element("status", "open")
                        .element("branch", branch)
                        .element("base", base)
                        .element("url", "https://entire.example/changes/" + number));
    }

    EntirePluginCredentials register() throws IOException {
        EntirePluginCredentials credentials = new EntirePluginCredentials(
                CredentialsScope.GLOBAL, CREDENTIALS_ID, null, keyPair.getPrivateKey(), keyPair.getPublicKey());
        credentials.setCoreUrl(base);
        credentials.setPluginSlug("jenkins-acme");
        credentials.setInstallationId("ins_01ABC");
        SystemCredentialsProvider provider = SystemCredentialsProvider.getInstance();
        provider.getCredentials().add(credentials);
        provider.save();
        return credentials;
    }

    private void repositories(HttpExchange exchange) throws IOException {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        JSONArray list = new JSONArray();
        synchronized (repositories) {
            repositories.forEach((id, entry) -> {
                if (authorization.startsWith("Bearer tok_") && !authorization.equals("Bearer " + token(id))) {
                    return;
                }
                list.add(new JSONObject()
                        .element("id", id)
                        .element("full_name", entry.fullName())
                        .element("path", "/et/" + entry.fullName())
                        .element("clone_url", entry.repository().dir.getAbsolutePath())
                        .element(
                                "placements",
                                new JSONArray()
                                        .element(new JSONObject()
                                                .element("region", "local")
                                                .element("role", "processing_primary")
                                                .element("api_base_url", base))));
            });
        }
        send(exchange, 200, new JSONObject().element("repositories", list).toString());
    }

    private void mint(HttpExchange exchange) throws IOException {
        JSONObject request =
                JSONObject.fromObject(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String repositoryId = request.getString("repository_id");
        mints.add(repositoryId + " " + request.getJSONObject("permissions"));
        send(
                exchange,
                201,
                new JSONObject()
                        .element("token", token(repositoryId))
                        .element("username", "x-access-token")
                        .element("expires_at", Instant.now().plus(tokenLifetime).toString())
                        .element("permissions", request.getJSONObject("permissions"))
                        .toString());
    }

    private void repositoryApi(HttpExchange exchange) throws IOException {
        String[] parts = exchange.getRequestURI()
                .getPath()
                .substring(exchange.getHttpContext().getPath().length())
                .split("/");
        if (!("Bearer " + token(parts[0])).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            send(exchange, 401, "{\"code\": \"unauthorized\"}");
            return;
        }
        Entry entry = parts.length == 2 ? repositories.get(parts[0]) : null;
        if (entry == null) {
            send(exchange, 404, "{\"code\": \"not_found\"}");
            return;
        }
        Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
        switch (exchange.getHttpContext().getPath() + "*/" + parts[1]) {
            case "/api/v1/repos/*/changes" ->
                send(
                        exchange,
                        200,
                        new JSONObject()
                                .element("items", entry.changes())
                                .element("total_count", entry.changes().size())
                                .toString());
            case "/api/v1/repos/*/tree" ->
                tree(exchange, entry.repository(), query.get("ref"), query.getOrDefault("path", ""));
            case "/api/v1/git/repos/*/branches" -> branches(exchange, entry.repository(), query.get("regex"));
            default -> send(exchange, 404, "{\"code\": \"not_found\"}");
        }
    }

    private static void branches(HttpExchange exchange, SampleRepository sample, String regex) throws IOException {
        Pattern pattern = regex == null ? null : Pattern.compile(regex);
        JSONArray branches = new JSONArray();
        try (Repository repository = sample.open()) {
            for (Ref ref : repository.getRefDatabase().getRefsByPrefix(Constants.R_HEADS)) {
                String name = ref.getName().substring(Constants.R_HEADS.length());
                if (pattern == null || pattern.matcher(name).find()) {
                    branches.add(new JSONObject()
                            .element("name", name)
                            .element("commitSHA", ref.getObjectId().name()));
                }
            }
        } catch (Exception e) {
            send(exchange, 500, "{\"detail\": \"" + e + "\"}");
            return;
        }
        send(exchange, 200, new JSONObject().element("branches", branches).toString());
    }

    private static void tree(HttpExchange exchange, SampleRepository sample, String ref, String path)
            throws IOException {
        try (Repository repository = sample.open();
                RevWalk walk = new RevWalk(repository)) {
            ObjectId commit = repository.resolve(ref);
            if (commit == null) {
                send(exchange, 404, problem("ref-not-found"));
                return;
            }
            ObjectId tree = walk.parseCommit(commit).getTree();
            if (!path.isEmpty()) {
                try (TreeWalk entry = TreeWalk.forPath(repository, path, tree)) {
                    if (entry == null || entry.getFileMode(0) != FileMode.TREE) {
                        send(exchange, 404, problem("path-not-found"));
                        return;
                    }
                    tree = entry.getObjectId(0);
                }
            }
            JSONArray entries = new JSONArray();
            try (TreeWalk walker = new TreeWalk(repository)) {
                walker.addTree(tree);
                while (walker.next()) {
                    FileMode mode = walker.getFileMode(0);
                    entries.add(new JSONObject()
                            .element("path", walker.getNameString())
                            .element(
                                    "type",
                                    mode == FileMode.TREE ? "tree" : mode == FileMode.GITLINK ? "commit" : "blob")
                            .element("mode", mode.toString())
                            .element("sha", walker.getObjectId(0).name())
                            .element("size", 0));
                }
            }
            send(
                    exchange,
                    200,
                    new JSONObject()
                            .element("sha", tree.name())
                            .element("truncated", false)
                            .element("entries", entries)
                            .toString());
        } catch (Exception e) {
            send(exchange, 500, "{\"detail\": \"" + e + "\"}");
        }
    }

    private static String problem(String type) {
        return "{\"type\": \"https://entire.com/errors/git-read/" + type + "\", \"title\": \"Not Found\"}";
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> query = new HashMap<>();
        if (raw != null) {
            for (String pair : raw.split("&")) {
                int equals = pair.indexOf('=');
                query.put(
                        URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
            }
        }
        return query;
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
