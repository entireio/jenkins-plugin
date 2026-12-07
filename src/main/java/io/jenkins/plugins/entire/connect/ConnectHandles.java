package io.jenkins.plugins.entire.connect;

import hudson.ProxyConfiguration;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import net.sf.json.JSONException;
import net.sf.json.JSONObject;

/** Hands a connect token to Entire, which keeps it and returns a short URL to send the browser to. */
final class ConnectHandles {
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final int MAX_ERROR_LENGTH = 300;

    static final class RejectedException extends Exception {
        private static final long serialVersionUID = 1L;

        RejectedException(String message) {
            super(message);
        }
    }

    private ConnectHandles() {}

    /** @return the URL on Entire to send the browser to */
    static URI create(String webApp, String template, String token)
            throws IOException, InterruptedException, RejectedException {
        URI uri = URI.create(webApp + "/api/v1/plugin-templates/" + URLEncoder.encode(template, StandardCharsets.UTF_8)
                + "/connect/handles");
        HttpRequest request = ProxyConfiguration.newHttpRequestBuilder(uri)
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        new JSONObject().element("connect_token", token).toString()))
                .build();
        HttpResponse<InputStream> response =
                ProxyConfiguration.newHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream());
        byte[] body;
        try (InputStream in = response.body()) {
            body = in.readNBytes(MAX_BODY_BYTES);
        }
        JSONObject json = json(body);
        if (response.statusCode() != 201) {
            String error = json == null ? null : sanitize(json.optString("error", null));
            String retry = response.statusCode() == 429
                    ? response.headers()
                            .firstValue("Retry-After")
                            .filter(s -> s.matches("\\d{1,5}"))
                            .map(s -> " Try again in " + s + " seconds.")
                            .orElse("")
                    : "";
            throw new RejectedException("Entire answered HTTP " + response.statusCode()
                    + (error == null ? "." : ": " + error + (error.endsWith(".") ? "" : ".")) + retry);
        }
        String connectUrl = json == null ? null : json.optString("connect_url", null);
        if (connectUrl == null) {
            throw new IOException("Entire's answer has no connect_url");
        }
        URI connect;
        try {
            connect = new URI(connectUrl);
        } catch (URISyntaxException e) {
            throw new IOException("Entire's connect_url is not a URL", e);
        }
        if (!("https".equals(connect.getScheme()) || "http".equals(connect.getScheme())) || connect.getHost() == null) {
            throw new IOException("Entire's connect_url is not an http or https URL");
        }
        return connect;
    }

    private static JSONObject json(byte[] body) {
        try {
            return JSONObject.fromObject(new String(body, StandardCharsets.UTF_8));
        } catch (JSONException e) {
            return null;
        }
    }

    private static String sanitize(String message) {
        if (message == null) {
            return null;
        }
        String clean = message.replaceAll("\\p{Cntrl}", " ").strip();
        if (clean.isEmpty()) {
            return null;
        }
        return clean.length() > MAX_ERROR_LENGTH ? clean.substring(0, MAX_ERROR_LENGTH) + "…" : clean;
    }
}
