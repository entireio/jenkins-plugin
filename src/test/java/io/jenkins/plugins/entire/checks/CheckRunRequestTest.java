package io.jenkins.plugins.entire.checks;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.startsWith;

import io.jenkins.plugins.checks.api.ChecksAnnotation;
import io.jenkins.plugins.checks.api.ChecksConclusion;
import io.jenkins.plugins.checks.api.ChecksDetails;
import io.jenkins.plugins.checks.api.ChecksOutput;
import io.jenkins.plugins.checks.api.ChecksStatus;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import net.sf.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CheckRunRequestTest {
    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00.123456Z");
    private static final CheckSuite SUITE =
            new CheckSuite("acme-api", "acme » api", "acme/api/main#7", "https://jenkins.example/job/7/");

    @Test
    void mapsACompletedCheckOntoARunInTheBuildsSuite() {
        ChecksDetails details = new ChecksDetails.ChecksDetailsBuilder()
                .withName("Unit Tests")
                .withStatus(ChecksStatus.COMPLETED)
                .withConclusion(ChecksConclusion.FAILURE)
                .withDetailsURL("https://jenkins.example/job/7/testReport/")
                .withStartedAt(LocalDateTime.parse("2026-11-27T09:58:00"))
                .withCompletedAt(LocalDateTime.parse("2026-11-27T09:59:30.5"))
                .withOutput(new ChecksOutput.ChecksOutputBuilder()
                        .withTitle("2 tests failed")
                        .withSummary("12 passed, 2 failed")
                        .withText("* `FooTest.bar`")
                        .withAnnotations(List.of(new ChecksAnnotation.ChecksAnnotationBuilder()
                                .withPath("src/Foo.java")
                                .withLine(3)
                                .withAnnotationLevel(ChecksAnnotation.ChecksAnnotationLevel.FAILURE)
                                .withMessage("boom")
                                .build()))
                        .build())
                .build();

        JSONObject request = request(details);

        assertThat(request, is(JSONObject.fromObject("""
                {
                  "branch": "main",
                  "check_suite": {
                    "key": "acme-api",
                    "name": "acme » api",
                    "external_id": "acme/api/main#7",
                    "details_url": "https://jenkins.example/job/7/"
                  },
                  "check_runs": [{
                    "key": "unit-tests",
                    "name": "Unit Tests",
                    "external_id": "acme/api/main#7/unit-tests",
                    "status": "completed",
                    "conclusion": "failure",
                    "external_updated_at": "2026-11-27T10:00:00.123Z",
                    "started_at": "2026-11-27T09:58:00Z",
                    "completed_at": "2026-11-27T09:59:30.500Z",
                    "details_url": "https://jenkins.example/job/7/testReport/",
                    "output": {"title": "2 tests failed", "summary": "12 passed, 2 failed\\n\\n* `FooTest.bar`"}
                  }]
                }
                """)));
    }

    @ParameterizedTest
    @CsvSource({
        "COMPLETED, SUCCESS, completed, success",
        "COMPLETED, FAILURE, completed, failure",
        "COMPLETED, NEUTRAL, completed, neutral",
        "COMPLETED, CANCELED, completed, cancelled",
        "COMPLETED, SKIPPED, completed, skipped",
        "COMPLETED, TIME_OUT, completed, timed_out",
        "COMPLETED, ACTION_REQUIRED, completed, action_required",
        "COMPLETED, NONE, completed, neutral",
        "NONE, SUCCESS, completed, success",
        "QUEUED, NONE, queued, ",
        "IN_PROGRESS, NONE, in_progress, ",
        "NONE, NONE, queued, ",
    })
    void mapsStatusesAndConclusions(
            ChecksStatus status, ChecksConclusion conclusion, String expectedStatus, String expectedConclusion) {
        JSONObject run = run(new ChecksDetails.ChecksDetailsBuilder()
                .withName("Jenkins")
                .withStatus(status)
                .withConclusion(conclusion)
                .build());

        assertThat(run.getString("status"), is(expectedStatus));
        assertThat(run.optString("conclusion", null), is(expectedConclusion));
    }

    @Test
    void sendsCompletedAtOnlyForCompletedRuns() {
        JSONObject run = run(new ChecksDetails.ChecksDetailsBuilder()
                .withName("Jenkins")
                .withStatus(ChecksStatus.IN_PROGRESS)
                .withStartedAt(LocalDateTime.parse("2026-11-27T09:58:00"))
                .withCompletedAt(LocalDateTime.parse("2026-11-27T09:59:00"))
                .build());

        assertThat(run.getString("started_at"), is("2026-11-27T09:58:00Z"));
        assertThat(run.has("completed_at"), is(false));
    }

    @Test
    void keepsTimestampsInOrderAndOutOfTheFuture() {
        JSONObject run = run(new ChecksDetails.ChecksDetailsBuilder()
                .withName("Jenkins")
                .withStatus(ChecksStatus.COMPLETED)
                .withConclusion(ChecksConclusion.SUCCESS)
                .withStartedAt(LocalDateTime.parse("2026-11-27T10:05:00"))
                .withCompletedAt(LocalDateTime.parse("2026-11-27T09:00:00"))
                .build());

        assertThat(run.getString("started_at"), is("2026-11-27T10:00:00.123Z"));
        assertThat(run.getString("completed_at"), is("2026-11-27T10:00:00.123Z"));
    }

    @Test
    void sendsOnlyHttpsDetailsUrlsWithoutCredentials() {
        assertThat(detailsUrl("https://ci.example/x"), is("https://ci.example/x"));
        assertThat(detailsUrl("http://ci.example/x"), is(SUITE.detailsUrl()));
        assertThat(detailsUrl("https://user:secret@ci.example/x"), is(SUITE.detailsUrl()));
        assertThat(detailsUrl(""), is(SUITE.detailsUrl()));
        assertThat(detailsUrl("not a url"), is(SUITE.detailsUrl()));
    }

    @Test
    void omitsDetailsUrlsItCannotSend() {
        CheckSuite suite = new CheckSuite("job", "job", "job#1", null);
        String json = CheckRunRequest.of(
                        suite,
                        "main",
                        "Jenkins",
                        new ChecksDetails.ChecksDetailsBuilder()
                                .withName("Jenkins")
                                .withDetailsURL("http://localhost:8080/job/1/")
                                .build(),
                        NOW)
                .toString();

        assertThat(json.contains("details_url"), is(false));
    }

    @Test
    void truncatesTheTitleToTheDocumentedLimit() {
        String title = "é".repeat(300);

        String sent =
                output(new ChecksOutput.ChecksOutputBuilder().withTitle(title)).getString("title");

        assertThat(sent.codePointCount(0, sent.length()), is(255));
        assertThat(sent, endsWith("é…"));
    }

    @Test
    void truncatesTheSummaryToTheDocumentedNumberOfBytes() {
        String summary = "a" + "€".repeat(30_000);
        String text = "b".repeat(10_000);

        String sent = output(new ChecksOutput.ChecksOutputBuilder()
                        .withSummary(summary)
                        .withText(text))
                .getString("summary");

        assertThat(sent.getBytes(StandardCharsets.UTF_8).length, lessThanOrEqualTo(65_535));
        assertThat(sent, startsWith("a€€€"));
        assertThat(sent, endsWith(CheckRunRequest.TRUNCATED));
        assertThat(sent.contains("bbb"), is(false));
    }

    @Test
    void omitsAnEmptyOutput() {
        JSONObject run = run(new ChecksDetails.ChecksDetailsBuilder()
                .withName("Jenkins")
                .withOutput(new ChecksOutput.ChecksOutputBuilder()
                        .withTitle("")
                        .withSummary("")
                        .build())
                .build());

        assertThat(run.has("output"), is(false));
    }

    @Test
    void escapesTextThatLooksLikeJson() {
        String json = CheckRunRequest.of(
                        SUITE,
                        "main",
                        "Jenkins",
                        new ChecksDetails.ChecksDetailsBuilder()
                                .withName("Jenkins")
                                .withOutput(new ChecksOutput.ChecksOutputBuilder()
                                        .withTitle("\"quoted\"")
                                        .withSummary("{\"a\": [1]}\n\ttab\u0001")
                                        .build())
                                .build(),
                        NOW)
                .toString();

        assertThat(json, containsString("\"title\":\"\\\"quoted\\\"\""));
        assertThat(json, containsString("\"summary\":\"{\\\"a\\\": [1]}\\n\\ttab\\u0001\""));
    }

    @Test
    void boundsExternalIds() {
        String longJob = "folder/".repeat(40) + "job#12";

        String id = CheckRunRequest.externalId(longJob);

        assertThat(id, startsWith("sha256-"));
        assertThat(id.length(), is(71));
        assertThat(CheckRunRequest.externalId(longJob), is(id));
        assertThat(CheckRunRequest.externalId("job#12"), is("job#12"));
    }

    @Test
    void derivesReadableKeys() {
        assertThat(CheckRunRequest.key("Java Compiler"), is("java-compiler"));
        assertThat(CheckRunRequest.key("acme/api"), is("acme-api"));
        assertThat(CheckRunRequest.key("  Tests (unit) "), is("tests-unit"));
        assertThat(CheckRunRequest.key("テスト"), is("テスト"));
        assertThat(CheckRunRequest.key("!!!"), is("check"));
    }

    private static JSONObject request(ChecksDetails details) {
        return CheckRunRequest.of(SUITE, "main", details.getName().orElseThrow(), details, NOW);
    }

    private static JSONObject run(ChecksDetails details) {
        return request(details).getJSONArray("check_runs").getJSONObject(0);
    }

    private static JSONObject output(ChecksOutput.ChecksOutputBuilder output) {
        return run(new ChecksDetails.ChecksDetailsBuilder()
                        .withName("Jenkins")
                        .withOutput(output.build())
                        .build())
                .getJSONObject("output");
    }

    private static String detailsUrl(String url) {
        return run(new ChecksDetails.ChecksDetailsBuilder()
                        .withName("Jenkins")
                        .withDetailsURL(url)
                        .build())
                .getString("details_url");
    }
}
