package io.jenkins.plugins.entire.webhook;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import java.time.Instant;

/**
 * A verified webhook delivery from Entire.
 *
 * @see <a href="https://docs.entire.com/guides/api/plugins/webhooks">Receive webhooks</a>
 */
public sealed interface EntireEvent permits RefEvent, TrailChangeEvent, TrailChangeGatesEvent {
    Delivery delivery();

    default String type() {
        return delivery().eventType();
    }

    /**
     * The envelope around every event.
     *
     * @param deliveryId the same across Entire's retries of one delivery
     * @param pluginSlug the plugin the delivery is for, matching {@code EntirePluginCredentials.getPluginSlug()}
     * @param installationId matches {@code EntirePluginCredentials.getInstallationId()}
     * @param coreUrl the delivering cell's Core; not necessarily the credential's Core URL
     * @param apiUrl the delivering cell's API, where the repository's check runs go
     * @param eventId the same for every installation that receives the event
     */
    record Delivery(
            String deliveryId,
            String pluginSlug,
            String installationId,
            @CheckForNull String coreUrl,
            @CheckForNull String apiUrl,
            String eventId,
            String eventType,
            @CheckForNull Instant eventTime) {}

    /**
     * @param defaultBranch a full ref such as {@code refs/heads/main}; Entire sends it on ref events only
     */
    record Repository(
            String id,
            @CheckForNull String path,
            @CheckForNull String defaultBranch,
            @CheckForNull String cloneUrl,
            @CheckForNull String entireCloneUrl) {}

    /**
     * @param id {@code user_<ULID>}, or {@code svc_...} for a service account
     */
    record Account(String id, @CheckForNull String handle) {}

    /** A git identity, as recorded in the commit and not verified by Entire. */
    record Person(@CheckForNull String name, @CheckForNull String email) {}

    record Commit(
            @CheckForNull String subject,
            @CheckForNull Person author,
            @CheckForNull Person committer) {}

    record Trail(String id, long number) {}
}
