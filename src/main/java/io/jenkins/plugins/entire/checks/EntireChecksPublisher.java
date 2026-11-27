package io.jenkins.plugins.entire.checks;

import hudson.model.TaskListener;
import io.jenkins.plugins.checks.api.ChecksDetails;
import io.jenkins.plugins.checks.api.ChecksPublisher;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import io.jenkins.plugins.entire.api.EntireApiException;
import io.jenkins.plugins.entire.api.EntireClient;
import io.jenkins.plugins.entire.api.Repository;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.sf.json.JSONObject;

final class EntireChecksPublisher extends ChecksPublisher {
    private static final Logger LOGGER = Logger.getLogger(EntireChecksPublisher.class.getName());
    private static final Set<Integer> RETRYABLE = Set.of(429, 502, 503, 504);
    private static final Duration MAX_RETRY_DELAY = Duration.ofSeconds(10);

    private final EntireCheckTarget target;
    private final CheckSuite suite;
    private final Supplier<EntirePluginCredentials> credentials;
    private final TaskListener listener;
    private final Clock clock;

    EntireChecksPublisher(
            EntireCheckTarget target,
            CheckSuite suite,
            Supplier<EntirePluginCredentials> credentials,
            TaskListener listener,
            Clock clock) {
        this.target = target;
        this.suite = suite;
        this.credentials = credentials;
        this.listener = listener;
        this.clock = clock;
    }

    @Override
    public void publish(ChecksDetails details) {
        String name = details.getName().filter(n -> !n.isBlank()).orElse(null);
        if (name == null) {
            log(Level.WARNING, "Not reporting a check without a name", null);
            return;
        }
        try {
            EntirePluginCredentials found = credentials.get();
            if (found == null) {
                log(
                        Level.WARNING,
                        "Could not report check '" + name + "': credentials '" + target.credentialsId() + "' not found",
                        null);
                return;
            }
            write(found.client(), CheckRunRequest.of(suite, target.branch(), name, details, clock.instant()));
        } catch (EntireApiException e) {
            log(Level.WARNING, "Could not report check '" + name + "': " + e.getMessage(), null);
        } catch (IOException | RuntimeException e) {
            log(Level.WARNING, "Could not report check '" + name + "': " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log(Level.WARNING, "Interrupted while reporting check '" + name + "'", e);
        }
    }

    private void write(EntireClient client, JSONObject request) throws IOException, InterruptedException {
        Repository repository = repository(client);
        try {
            client.writeCheckRuns(repository, target.headSha(), request);
        } catch (EntireApiException e) {
            if (e.getStatus() == 409 && "wrong_cell".equals(e.getCode())) {
                client.writeCheckRuns(repository(client), target.headSha(), request);
            } else if (RETRYABLE.contains(e.getStatus())) {
                Duration delay = e.getRetryAfter().orElse(Duration.ofSeconds(1));
                Thread.sleep((delay.compareTo(MAX_RETRY_DELAY) > 0 ? MAX_RETRY_DELAY : delay).toMillis());
                client.writeCheckRuns(repository, target.headSha(), request);
            } else {
                throw e;
            }
        }
    }

    private Repository repository(EntireClient client) throws IOException, InterruptedException {
        return client.listRepositories().stream()
                .filter(repository -> repository.id().equals(target.repositoryId()))
                .findFirst()
                .orElseThrow(
                        () -> new IOException("the installation does not cover repository " + target.repositoryId()));
    }

    private void log(Level level, String message, Throwable cause) {
        listener.getLogger().println("[Entire] " + message);
        LOGGER.log(level, message, cause);
    }
}
