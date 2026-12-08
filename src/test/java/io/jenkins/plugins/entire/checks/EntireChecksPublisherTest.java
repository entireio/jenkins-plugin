package io.jenkins.plugins.entire.checks;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import hudson.model.Job;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.util.StreamTaskListener;
import io.jenkins.plugins.checks.api.ChecksConclusion;
import io.jenkins.plugins.checks.api.ChecksDetails;
import io.jenkins.plugins.checks.api.ChecksPublisher;
import io.jenkins.plugins.checks.api.ChecksPublisherFactory;
import io.jenkins.plugins.checks.api.ChecksStatus;
import io.jenkins.plugins.entire.Ed25519KeyPair;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import jenkins.model.JenkinsLocationConfiguration;
import net.sf.json.JSONObject;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestExtension;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class EntireChecksPublisherTest {
    private static final String SLUG = "jenkins-acme";
    private static final String INSTALLATION = "ins_01ABC";
    private static final String BASE = "/api/v1/plugins/" + SLUG + "/installations/" + INSTALLATION;
    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String CHECK_RUNS = "/api/v1/repos/repo_01M3/commits/" + SHA + "/check-runs";
    private static final EntireCheckTarget TARGET =
            new EntireCheckTarget("entire", "repo_01M3", SHA, "refs/heads/main");
    private static final String PUBLISH_TESTS =
            "publishChecks name: 'Unit Tests', title: 'All passed', summary: 'Ran 3 tests', "
                    + "detailsURL: 'https://reports.example/3'";

    private final List<Write> writes = new CopyOnWriteArrayList<>();
    private final List<JSONObject> mints = new CopyOnWriteArrayList<>();
    private final AtomicInteger listings = new AtomicInteger();
    private final List<String> listingAuthorizations = new CopyOnWriteArrayList<>();
    private final Queue<Response> responses = new ConcurrentLinkedQueue<>();
    private volatile Response defaultResponse = new Response(200, null, "{\"check_suite\": {}, \"results\": []}");
    private HttpServer server;
    private String origin;

    private record Write(String path, String authorization, JSONObject body) {
        JSONObject suite() {
            return body.getJSONObject("check_suite");
        }

        JSONObject run() {
            return body.getJSONArray("check_runs").getJSONObject(0);
        }
    }

    private record Response(int status, String retryAfter, String body) {}

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext(BASE + "/repositories", exchange -> {
            listings.incrementAndGet();
            listingAuthorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            send(exchange, new Response(200, null, """
                    {"repositories": [{"id": "repo_01M3", "full_name": "acme/api",
                      "placements": [{"role": "processing_primary", "api_base_url": "%s"}]}],
                     "next_cursor": null}
                    """.formatted(origin)));
        });
        server.createContext(BASE + "/access-tokens", exchange -> {
            mints.add(JSONObject.fromObject(body(exchange)));
            send(exchange, new Response(201, null, """
                    {"token": "tok_checks", "username": "x-access-token", "expires_at": "2099-01-01T00:00:00Z",
                     "permissions": {"checks": "write"}}
                    """));
        });
        server.createContext("/api/v1/repos/", exchange -> {
            writes.add(new Write(
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    JSONObject.fromObject(body(exchange))));
            send(exchange, Optional.ofNullable(responses.poll()).orElse(defaultResponse));
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void reportsChecksOfClaimedBuildsAndLogsFailuresWithoutFailingTheBuild(JenkinsRule r) throws Exception {
        r.jenkins.setQuietPeriod(0);
        addCredentials();

        WorkflowJob elsewhere = r.createProject(WorkflowJob.class, "elsewhere");
        elsewhere.setDefinition(new CpsFlowDefinition(PUBLISH_TESTS, true));
        WorkflowRun unclaimed = r.buildAndAssertSuccess(elsewhere);
        assertThat(
                ChecksPublisherFactory.fromRun(unclaimed, TaskListener.NULL),
                instanceOf(ChecksPublisher.NullChecksPublisher.class));
        assertThat(
                ChecksPublisherFactory.fromJob(elsewhere, TaskListener.NULL),
                instanceOf(ChecksPublisher.NullChecksPublisher.class));
        r.assertLogContains("No suitable checks publisher found.", unclaimed);
        assertThat(writes, empty());

        SystemCredentialsProvider.getInstance().getCredentials().clear();
        WorkflowJob uncredentialed = r.createProject(WorkflowJob.class, "covered-uncredentialed");
        uncredentialed.setDefinition(new CpsFlowDefinition(PUBLISH_TESTS, true));
        r.assertLogContains(
                "[Entire] Could not report check 'Unit Tests': credentials 'entire' not found",
                r.buildAndAssertSuccess(uncredentialed));
        assertThat(writes, empty());

        addCredentials();
        JenkinsLocationConfiguration.get().setUrl("https://jenkins.example/");
        WorkflowJob job = r.createProject(WorkflowJob.class, "covered-pipeline");
        job.setDefinition(new CpsFlowDefinition(PUBLISH_TESTS, true));
        r.buildAndAssertSuccess(job);
        await(() -> find("covered-pipeline", "jenkins", "completed").isPresent()
                && find("covered-pipeline", "jenkins", "queued").isPresent());

        Write tests = find("covered-pipeline", "unit-tests", "completed").orElseThrow();
        assertThat(tests.path(), is(CHECK_RUNS));
        assertThat(tests.authorization(), is("Bearer tok_checks"));
        assertThat(tests.body().getString("branch"), is("main"));
        assertThat(tests.suite(), is(JSONObject.fromObject("""
                {"key": "covered-pipeline", "name": "covered-pipeline", "external_id": "covered-pipeline#1",
                 "details_url": "https://jenkins.example/job/covered-pipeline/1/"}
                """)));
        JSONObject run = tests.run();
        assertThat(run.getString("name"), is("Unit Tests"));
        assertThat(run.getString("external_id"), is("covered-pipeline#1/unit-tests"));
        assertThat(run.getString("conclusion"), is("success"));
        assertThat(run.getString("details_url"), is("https://reports.example/3"));
        assertThat(
                run.getJSONObject("output"),
                is(JSONObject.fromObject("{\"title\": \"All passed\", \"summary\": \"Ran 3 tests\"}")));

        Write status = find("covered-pipeline", "jenkins", "completed").orElseThrow();
        assertThat(status.run().getString("name"), is("Jenkins"));
        assertThat(status.run().getString("conclusion"), is("success"));
        assertThat(status.run().getString("external_id"), is("covered-pipeline#1/jenkins"));
        assertThat(
                find("covered-pipeline", "jenkins", "queued")
                        .orElseThrow()
                        .suite()
                        .getString("external_id"),
                is("covered-pipeline#1"));
        assertThat(
                mints,
                hasItems(
                        JSONObject.fromObject(
                                "{\"repository_id\": \"repo_01M3\", \"permissions\": {\"contents\": \"read\"}}"),
                        JSONObject.fromObject(
                                "{\"repository_id\": \"repo_01M3\", \"permissions\": {\"checks\": \"write\"}}")));
        assertThat(listingAuthorizations, everyItem(is("Bearer tok_checks")));

        defaultResponse =
                new Response(403, null, "{\"code\": \"forbidden\", \"detail\": \"Token lacks checks:write\"}");
        WorkflowJob refused = r.createProject(WorkflowJob.class, "covered-refused");
        refused.setDefinition(new CpsFlowDefinition(PUBLISH_TESTS, true));
        r.assertLogContains(
                "[Entire] Could not report check 'Unit Tests': Entire returned HTTP 403 forbidden: "
                        + "Token lacks checks:write",
                r.buildAndAssertSuccess(refused));
    }

    @Test
    void retriesAtTheNewPrimaryWhenTheRepositoryMoved() {
        responses.add(new Response(409, null, "{\"code\": \"wrong_cell\"}"));

        String log = publish();

        assertThat(writes, hasSize(2));
        assertThat(listings.get(), is(2));
        assertThat(log, is(""));
    }

    @Test
    void retriesOnceWhenEntireIsUnavailable() {
        responses.add(new Response(503, "0", "{}"));
        responses.add(new Response(503, "0", "{}"));

        String log = publish();

        assertThat(writes, hasSize(2));
        assertThat(log.startsWith("[Entire] Could not report check 'Lint': Entire returned HTTP 503"), is(true));
    }

    private EntirePluginCredentials credentials() {
        Ed25519KeyPair pair = Ed25519KeyPair.generate();
        EntirePluginCredentials credentials = new EntirePluginCredentials(
                CredentialsScope.GLOBAL, "entire", null, pair.getPrivateKey(), pair.getPublicKey());
        credentials.setCoreUrl(origin);
        credentials.setPluginSlug(SLUG);
        credentials.setInstallationId(INSTALLATION);
        return credentials;
    }

    private void addCredentials() throws IOException {
        SystemCredentialsProvider.getInstance().getCredentials().add(credentials());
        SystemCredentialsProvider.getInstance().save();
    }

    private String publish() {
        EntirePluginCredentials credentials = credentials();
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        new EntireChecksPublisher(
                        TARGET,
                        new CheckSuite("covered-freestyle", "covered-freestyle", "covered-freestyle#1", null),
                        () -> credentials,
                        new StreamTaskListener(log, StandardCharsets.UTF_8),
                        Clock.systemUTC())
                .publish(new ChecksDetails.ChecksDetailsBuilder()
                        .withName("Lint")
                        .withStatus(ChecksStatus.COMPLETED)
                        .withConclusion(ChecksConclusion.SUCCESS)
                        .build());
        return log.toString(StandardCharsets.UTF_8);
    }

    private Optional<Write> find(String suiteKey, String runKey, String status) {
        return writes.stream()
                .filter(write -> write.suite().getString("key").equals(suiteKey)
                        && write.run().getString("key").equals(runKey)
                        && write.run().getString("status").equals(status))
                .findFirst();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for check reports");
            }
            Thread.sleep(50);
        }
    }

    private static String body(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void send(HttpExchange exchange, Response response) throws IOException {
        if (response.retryAfter() != null) {
            exchange.getResponseHeaders().add("Retry-After", response.retryAfter());
        }
        byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(response.status(), bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @TestExtension
    public static class CoveredJobs extends EntireCheckTargetResolver {
        @Override
        public Optional<EntireCheckTarget> resolve(Run<?, ?> run) {
            return resolve(run.getParent());
        }

        @Override
        public Optional<EntireCheckTarget> resolve(Job<?, ?> job) {
            return job.getName().startsWith("covered") ? Optional.of(TARGET) : Optional.empty();
        }
    }
}
