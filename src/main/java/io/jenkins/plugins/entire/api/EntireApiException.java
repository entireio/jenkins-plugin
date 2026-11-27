package io.jenkins.plugins.entire.api;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import net.sf.json.JSONException;
import net.sf.json.JSONObject;

/** An RFC 9457 problem response from Entire. */
public class EntireApiException extends IOException {
    private static final long serialVersionUID = 1L;

    private final int status;
    private final String code;
    private final Duration retryAfter;

    EntireApiException(int status, String code, String detail, Duration retryAfter) {
        super("Entire returned HTTP " + status + (code != null ? " " + code : "")
                + (detail != null ? ": " + detail : ""));
        this.status = status;
        this.code = code;
        this.retryAfter = retryAfter;
    }

    static EntireApiException from(HttpResponse<String> response) {
        String code = null;
        String detail = null;
        try {
            JSONObject problem = JSONObject.fromObject(response.body());
            code = Optional.ofNullable(Json.string(problem, "code")).orElse(Json.string(problem, "type"));
            detail = Optional.ofNullable(Json.string(problem, "detail")).orElse(Json.string(problem, "title"));
        } catch (JSONException e) {
            // Not a problem document; the status alone has to do.
        }
        Duration retryAfter = response.headers()
                .firstValue("Retry-After")
                .flatMap(EntireApiException::seconds)
                .orElse(null);
        return new EntireApiException(response.statusCode(), code, detail, retryAfter);
    }

    private static Optional<Duration> seconds(String value) {
        try {
            return Optional.of(Duration.ofSeconds(Long.parseLong(value.trim())));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    public int getStatus() {
        return status;
    }

    /** The problem's {@code code} member, or its {@code type} URI when there is no code. */
    public String getCode() {
        return code;
    }

    public Optional<Duration> getRetryAfter() {
        return Optional.ofNullable(retryAfter);
    }
}
