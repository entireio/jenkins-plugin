package io.jenkins.plugins.entire.api;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import net.sf.json.JSONArray;
import net.sf.json.JSONObject;

/** Acts for one installation of an Entire plugin, through a regional Core. */
public final class EntireClient {
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final Duration REFRESH_BEFORE_EXPIRY = Duration.ofMinutes(5);
    private static final Duration SHORT_LIFETIME = Duration.ofMinutes(10);
    private static final int REPOSITORY_LISTING_ATTEMPTS = 3;

    private final URI core;
    private final String slug;
    private final String installationId;
    private final PrivateKey key;
    private final HttpClient http;
    private final Clock clock;
    private final ConcurrentMap<TokenScope, CachedToken> tokens = new ConcurrentHashMap<>();
    private final ConcurrentMap<TokenScope, Object> mintLocks = new ConcurrentHashMap<>();

    /**
     * @param core a Core origin such as {@code https://us.auth.entire.io}
     */
    public EntireClient(URI core, String slug, String installationId, PrivateKey key, HttpClient http, Clock clock) {
        this.core = URI.create(core.toString().replaceAll("/+$", ""));
        this.slug = slug;
        this.installationId = installationId;
        this.key = key;
        this.http = http;
        this.clock = clock;
    }

    /** The repositories the installation covers. Re-list rather than cache: customers change the selection. */
    public List<Repository> listRepositories() throws IOException, InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                return listRepositoryPages();
            } catch (EntireApiException e) {
                if (e.getStatus() != 409 || attempt == REPOSITORY_LISTING_ATTEMPTS) {
                    throw e;
                }
            }
        }
    }

    private List<Repository> listRepositoryPages() throws IOException, InterruptedException {
        List<Repository> repositories = new ArrayList<>();
        String cursor = null;
        do {
            String query = "per_page=100" + (cursor != null ? "&cursor=" + encode(cursor) : "");
            JSONObject body = send(HttpRequest.newBuilder(URI.create(installationUri("repositories") + "?" + query))
                    .GET());
            repositories.addAll(repositories(body));
            cursor = Json.string(body, "next_cursor");
        } while (cursor != null && !cursor.isEmpty());
        return repositories;
    }

    /**
     * One repository, listed with a token scoped to it, which Entire answers with that repository alone.
     *
     * @return empty when the installation does not cover the repository
     */
    public Optional<Repository> repository(String repositoryId) throws IOException, InterruptedException {
        AccessToken token;
        try {
            token = accessToken(repositoryId, Map.of("contents", "read"));
        } catch (EntireApiException e) {
            if (e.getStatus() == 404) {
                return Optional.empty();
            }
            throw e;
        }
        JSONObject body =
                send(HttpRequest.newBuilder(installationUri("repositories")).GET(), token.token());
        return repositories(body).stream()
                .filter(repository -> repositoryId.equals(repository.id()))
                .findFirst();
    }

    private static List<Repository> repositories(JSONObject body) {
        List<Repository> repositories = new ArrayList<>();
        JSONArray items = body.optJSONArray("repositories");
        if (items != null) {
            for (Object element : items) {
                JSONObject repository = (JSONObject) element;
                repositories.add(new Repository(
                        Json.string(repository, "id"),
                        Json.string(repository, "full_name"),
                        Json.string(repository, "path"),
                        Json.string(repository, "clone_url"),
                        Json.string(repository, "entire_clone_url"),
                        primaryApiBaseUrl(repository.optJSONArray("placements"))));
            }
        }
        return repositories;
    }

    /**
     * A token scoped to one repository, cached until shortly before it expires.
     *
     * @param permissions for example {@code contents=read}
     */
    public AccessToken accessToken(String repositoryId, Map<String, String> permissions)
            throws IOException, InterruptedException {
        return accessToken(repositoryId, permissions, Duration.ZERO);
    }

    /**
     * Like {@link #accessToken(String, Map)}, but re-mints when the cached token would expire within
     * {@code minimumValidity}, for callers that hold on to the token.
     */
    public AccessToken accessToken(String repositoryId, Map<String, String> permissions, Duration minimumValidity)
            throws IOException, InterruptedException {
        TokenScope scope = new TokenScope(repositoryId, new TreeMap<>(permissions));
        CachedToken cached = tokens.get(scope);
        if (cached != null && cached.isUsable(clock.instant(), minimumValidity)) {
            return cached.token();
        }
        synchronized (mintLocks.computeIfAbsent(scope, s -> new Object())) {
            cached = tokens.get(scope);
            if (cached != null && cached.isUsable(clock.instant(), minimumValidity)) {
                return cached.token();
            }
            Instant mintedAt = clock.instant();
            AccessToken token = mint(scope);
            tokens.put(scope, new CachedToken(token, refreshAt(mintedAt, token.expiresAt())));
            return token;
        }
    }

    private AccessToken mint(TokenScope scope) throws IOException, InterruptedException {
        JSONObject request = new JSONObject()
                .element("repository_id", scope.repositoryId())
                .element("permissions", JSONObject.fromObject(scope.permissions()));
        JSONObject body = send(HttpRequest.newBuilder(installationUri("access-tokens"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(request.toString())));
        Map<String, String> granted = new TreeMap<>();
        JSONObject permissions = body.optJSONObject("permissions");
        if (permissions != null) {
            for (Object name : permissions.keySet()) {
                granted.put((String) name, Json.string(permissions, (String) name));
            }
        }
        return new AccessToken(
                Json.string(body, "token"),
                Json.string(body, "username"),
                Instant.parse(Json.string(body, "expires_at")),
                Map.copyOf(granted));
    }

    private static Instant refreshAt(Instant mintedAt, Instant expiresAt) {
        Duration lifetime = Duration.between(mintedAt, expiresAt);
        return lifetime.compareTo(SHORT_LIFETIME) < 0
                ? mintedAt.plus(lifetime.dividedBy(2))
                : expiresAt.minus(REFRESH_BEFORE_EXPIRY);
    }

    private static String primaryApiBaseUrl(JSONArray placements) {
        if (placements == null) {
            return null;
        }
        for (Object element : placements) {
            JSONObject placement = (JSONObject) element;
            if ("processing_primary".equals(Json.string(placement, "role"))) {
                return Json.string(placement, "api_base_url");
            }
        }
        return null;
    }

    private URI installationUri(String resource) {
        return URI.create(core + "/api/v1/plugins/" + slug + "/installations/" + installationId + "/" + resource);
    }

    private JSONObject send(HttpRequest.Builder builder) throws IOException, InterruptedException {
        return send(builder, PluginJwt.sign(key, core, slug, installationId, clock.instant()));
    }

    private JSONObject send(HttpRequest.Builder builder, String bearer) throws IOException, InterruptedException {
        HttpRequest request = builder.timeout(TIMEOUT)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + bearer)
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw EntireApiException.from(response);
        }
        return JSONObject.fromObject(response.body());
    }

    /**
     * Reports one check suite, and any runs in it, on a commit, at the repository's processing primary.
     *
     * @param sha the full commit SHA
     * @param request a {@code CheckRunsWrite} document
     * @return the {@code CheckRunsWriteResult}
     */
    public JSONObject writeCheckRuns(Repository repository, String sha, JSONObject request)
            throws IOException, InterruptedException {
        if (repository.apiBaseUrl() == null) {
            throw new IOException("Repository " + repository.id() + " has no processing primary");
        }
        AccessToken token = accessToken(repository.id(), Map.of("checks", "write"));
        URI uri = URI.create(repository.apiBaseUrl().replaceAll("/+$", "") + "/api/v1/repos/" + repository.id()
                + "/commits/" + sha + "/check-runs");
        HttpRequest httpRequest = HttpRequest.newBuilder(uri)
                .timeout(TIMEOUT)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token.token())
                .POST(HttpRequest.BodyPublishers.ofString(request.toString()))
                .build();
        HttpResponse<String> response = http.send(httpRequest, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw EntireApiException.from(response);
        }
        return JSONObject.fromObject(response.body());
    }

    /**
     * The repository's trail changes, most recently updated first.
     *
     * @param statuses for example {@code open} and {@code draft}; empty for every status
     */
    public List<Change> listChanges(Repository repository, Collection<String> statuses)
            throws IOException, InterruptedException {
        List<Change> changes = new ArrayList<>();
        String cursor = null;
        do {
            StringBuilder query = new StringBuilder("per_page=100");
            if (!statuses.isEmpty()) {
                query.append("&status=").append(encode(String.join(",", statuses)));
            }
            if (cursor != null) {
                query.append("&cursor=").append(encode(cursor));
            }
            JSONObject body = sendToRepository(repository, "repos", "changes", query.toString());
            JSONArray items = body.optJSONArray("items");
            if (items != null) {
                for (Object element : items) {
                    JSONObject item = (JSONObject) element;
                    changes.add(new Change(
                            Json.string(item, "id"),
                            item.getLong("number"),
                            Json.string(item, "title"),
                            Json.string(item, "status"),
                            Json.string(item, "branch"),
                            Json.string(item, "base"),
                            Json.string(item, "url")));
                }
            }
            cursor = Json.string(body, "next_cursor");
        } while (cursor != null && !cursor.isEmpty());
        return changes;
    }

    /**
     * Lists one directory of the repository.
     *
     * @param path relative to the repository root; empty for the root
     * @return empty when the ref resolves but the path is absent or names a file
     */
    public Optional<List<TreeEntry>> tree(Repository repository, String ref, String path)
            throws IOException, InterruptedException {
        String query = "ref=" + encode(ref) + (path.isEmpty() ? "" : "&path=" + encode(path));
        JSONObject body;
        try {
            body = sendToRepository(repository, "repos", "tree", query);
        } catch (EntireApiException e) {
            if (e.getStatus() == 404 && e.getCode() != null && e.getCode().endsWith("path-not-found")) {
                return Optional.empty();
            }
            throw e;
        }
        List<TreeEntry> entries = new ArrayList<>();
        JSONArray array = body.optJSONArray("entries");
        if (array != null) {
            for (Object element : array) {
                JSONObject entry = (JSONObject) element;
                entries.add(new TreeEntry(
                        Json.string(entry, "path"), Json.string(entry, "type"), Json.string(entry, "mode")));
            }
        }
        return Optional.of(entries);
    }

    /**
     * The repository's branches and the commits they point to.
     *
     * @param regex keeps only branches whose names match; null for every branch
     */
    public List<Branch> listBranches(Repository repository, @CheckForNull String regex)
            throws IOException, InterruptedException {
        List<Branch> branches = new ArrayList<>();
        String pageToken = null;
        do {
            StringBuilder query = new StringBuilder("pageSize=500");
            if (regex != null) {
                query.append("&regex=").append(encode(regex));
            }
            if (pageToken != null) {
                query.append("&pageToken=").append(encode(pageToken));
            }
            JSONObject body = sendToRepository(repository, "git/repos", "branches", query.toString());
            JSONArray items = body.optJSONArray("branches");
            if (items != null) {
                for (Object element : items) {
                    JSONObject item = (JSONObject) element;
                    branches.add(new Branch(Json.string(item, "name"), Json.string(item, "commitSHA")));
                }
            }
            pageToken = Json.string(body, "nextPageToken");
        } while (pageToken != null && !pageToken.isEmpty());
        return branches;
    }

    private JSONObject sendToRepository(Repository repository, String collection, String resource, String query)
            throws IOException, InterruptedException {
        if (repository.apiBaseUrl() == null) {
            throw new IOException("Repository " + repository.id() + " has no processing primary placement yet");
        }
        String token = accessToken(repository.id(), Map.of("contents", "read")).token();
        URI uri = URI.create(repository.apiBaseUrl().replaceAll("/+$", "") + "/api/v1/" + collection + "/"
                + encode(repository.id()) + "/" + resource + "?" + query);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(TIMEOUT)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw EntireApiException.from(response);
        }
        return JSONObject.fromObject(response.body());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private record TokenScope(String repositoryId, Map<String, String> permissions) {}

    private record CachedToken(AccessToken token, Instant refreshAt) {
        boolean isUsable(Instant now, Duration minimumValidity) {
            return now.isBefore(refreshAt) && !now.plus(minimumValidity).isAfter(token.expiresAt());
        }
    }
}
