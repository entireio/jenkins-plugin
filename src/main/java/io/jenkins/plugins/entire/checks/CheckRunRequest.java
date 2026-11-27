package io.jenkins.plugins.entire.checks;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import io.jenkins.plugins.checks.api.ChecksConclusion;
import io.jenkins.plugins.checks.api.ChecksDetails;
import io.jenkins.plugins.checks.api.ChecksOutput;
import io.jenkins.plugins.checks.api.ChecksStatus;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.sf.json.JSONArray;
import net.sf.json.JSONObject;

/** Maps a checks-api check onto an Entire {@code CheckRunsWrite} request: one run in the build's suite. */
final class CheckRunRequest {
    static final int MAX_TITLE_CHARACTERS = 255;
    static final int MAX_SUMMARY_BYTES = 65_535;
    static final int MAX_EXTERNAL_ID_BYTES = 255;
    static final String TRUNCATED = "\n\n… (truncated; see the build in Jenkins for the full report)";

    private CheckRunRequest() {}

    /**
     * The suite is sent without state, so Entire derives its result from its runs.
     *
     * @param now when the check's state changed in Jenkins
     */
    static JSONObject of(CheckSuite suite, String branch, String name, ChecksDetails details, Instant now) {
        Instant updatedAt = now.truncatedTo(ChronoUnit.MILLIS);
        String runKey = key(name);
        boolean completed = details.getStatus() == ChecksStatus.COMPLETED
                || (details.getStatus() == ChecksStatus.NONE && details.getConclusion() != ChecksConclusion.NONE);

        JSONObject run = new JSONObject()
                .element("key", runKey)
                .element("name", name)
                .element("external_id", externalId(suite.externalId() + "/" + runKey))
                .element("status", completed ? "completed" : status(details.getStatus()));
        if (completed) {
            run.element("conclusion", conclusion(details.getConclusion()));
        }
        run.element("external_updated_at", timestamp(updatedAt));
        Optional<Instant> startedAt = details.getStartedAt().map(t -> notAfter(t, updatedAt));
        startedAt.ifPresent(t -> run.element("started_at", timestamp(t)));
        if (completed) {
            details.getCompletedAt()
                    .map(t -> notAfter(t, updatedAt))
                    .map(t -> startedAt.filter(t::isBefore).orElse(t))
                    .ifPresent(t -> run.element("completed_at", timestamp(t)));
        }
        Optional.ofNullable(httpsUrl(details.getDetailsURL().orElse(null)))
                .or(() -> Optional.ofNullable(suite.detailsUrl()))
                .ifPresent(url -> run.element("details_url", url));
        details.getOutput().flatMap(CheckRunRequest::output).ifPresent(output -> run.element("output", output));

        JSONObject checkSuite = new JSONObject()
                .element("key", suite.key())
                .element("name", suite.name())
                .element("external_id", externalId(suite.externalId()));
        if (suite.detailsUrl() != null) {
            checkSuite.element("details_url", suite.detailsUrl());
        }

        JSONArray runs = new JSONArray();
        runs.add(run);
        return new JSONObject()
                .element("branch", branch)
                .element("check_suite", checkSuite)
                .element("check_runs", runs);
    }

    static String key(String name) {
        String key = name.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}._-]+", "-")
                .replaceAll("^-+|-+$", "");
        return key.isEmpty() ? "check" : key;
    }

    static String externalId(String id) {
        if (utf8Length(id) <= MAX_EXTERNAL_ID_BYTES) {
            return id;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
            return "sha256-" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Entire accepts only HTTPS links without credentials. */
    @CheckForNull
    static String httpsUrl(@CheckForNull String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            URI uri = new URI(url.trim());
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null) {
                return uri.toString();
            }
        } catch (URISyntaxException e) {
            return null;
        }
        return null;
    }

    private static String status(ChecksStatus status) {
        return status == ChecksStatus.IN_PROGRESS ? "in_progress" : "queued";
    }

    private static String conclusion(ChecksConclusion conclusion) {
        return switch (conclusion) {
            case SUCCESS -> "success";
            case FAILURE -> "failure";
            case CANCELED -> "cancelled";
            case SKIPPED -> "skipped";
            case TIME_OUT -> "timed_out";
            case ACTION_REQUIRED -> "action_required";
            case NEUTRAL, NONE -> "neutral";
        };
    }

    private static Optional<JSONObject> output(ChecksOutput output) {
        JSONObject result = new JSONObject();
        output.getTitle()
                .filter(title -> !title.isBlank())
                .ifPresent(title -> result.element("title", truncateCharacters(title, MAX_TITLE_CHARACTERS)));
        List<String> parts = new ArrayList<>();
        output.getSummary().filter(s -> !s.isBlank()).ifPresent(parts::add);
        output.getText().filter(s -> !s.isBlank()).ifPresent(parts::add);
        if (!parts.isEmpty()) {
            result.element("summary", truncateBytes(String.join("\n\n", parts), MAX_SUMMARY_BYTES));
        }
        return result.isEmpty() ? Optional.empty() : Optional.of(result);
    }

    private static Instant notAfter(LocalDateTime time, Instant limit) {
        Instant instant = time.toInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
        return instant.isAfter(limit) ? limit : instant;
    }

    private static String timestamp(Instant instant) {
        return DateTimeFormatter.ISO_INSTANT.format(instant);
    }

    static String truncateCharacters(String text, int max) {
        if (text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max - 1)) + "…";
    }

    static String truncateBytes(String text, int max) {
        if (utf8Length(text) <= max) {
            return text;
        }
        int budget = max - utf8Length(TRUNCATED);
        int end = 0;
        int bytes = 0;
        while (end < text.length()) {
            int codePoint = text.codePointAt(end);
            int length = utf8Length(codePoint);
            if (bytes + length > budget) {
                break;
            }
            bytes += length;
            end += Character.charCount(codePoint);
        }
        return text.substring(0, end) + TRUNCATED;
    }

    private static int utf8Length(String text) {
        return text.codePoints().map(CheckRunRequest::utf8Length).sum();
    }

    private static int utf8Length(int codePoint) {
        if (codePoint < 0x80) {
            return 1;
        } else if (codePoint < 0x800) {
            return 2;
        } else if (codePoint < 0x10000) {
            return 3;
        }
        return 4;
    }
}
