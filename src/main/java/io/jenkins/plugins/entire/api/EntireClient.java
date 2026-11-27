package io.jenkins.plugins.entire.api;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
        JSONObject body =
                send(HttpRequest.newBuilder(installationUri("repositories")).GET());
        List<Repository> repositories = new ArrayList<>();
        for (Object element : body.optJSONArray("repositories")) {
            JSONObject repository = (JSONObject) element;
            repositories.add(new Repository(
                    Json.string(repository, "id"),
                    Json.string(repository, "full_name"),
                    Json.string(repository, "path"),
                    Json.string(repository, "clone_url"),
                    Json.string(repository, "entire_clone_url"),
                    primaryApiBaseUrl(repository.optJSONArray("placements"))));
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
        TokenScope scope = new TokenScope(repositoryId, new TreeMap<>(permissions));
        CachedToken cached = tokens.get(scope);
        if (cached != null && cached.isFresh(clock.instant())) {
            return cached.token();
        }
        synchronized (mintLocks.computeIfAbsent(scope, s -> new Object())) {
            cached = tokens.get(scope);
            if (cached != null && cached.isFresh(clock.instant())) {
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
        HttpRequest request = builder.timeout(TIMEOUT)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + PluginJwt.sign(key, core, slug, installationId, clock.instant()))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw EntireApiException.from(response);
        }
        return JSONObject.fromObject(response.body());
    }

    private record TokenScope(String repositoryId, Map<String, String> permissions) {}

    private record CachedToken(AccessToken token, Instant refreshAt) {
        boolean isFresh(Instant now) {
            return now.isBefore(refreshAt);
        }
    }
}
