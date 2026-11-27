package io.jenkins.plugins.entire.webhook;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import java.time.Instant;
import java.util.Map;

/**
 * {@code trail.change.opened}, {@code .updated}, {@code .closed}, {@code .reopened} or {@code .merged}: one
 * repository's change on a trail.
 *
 * @param changedFields keyed by {@code state}, {@code title}, {@code branch}, {@code base} or {@code head_sha};
 *     empty on {@code trail.change.opened}
 * @param commit the {@code head_sha} commit when a push or the change opening set it, otherwise null
 */
public record TrailChangeEvent(
        Delivery delivery,
        Repository repository,
        @CheckForNull Trail trail,
        Change change,
        Map<String, FieldChange> changedFields,
        @CheckForNull Account actor,
        @CheckForNull Commit commit)
        implements EntireEvent {
    public TrailChangeEvent {
        changedFields = Map.copyOf(changedFields);
    }

    /**
     * @param number the change's number within its repository
     * @param state {@code draft}, {@code open}, {@code closed} or {@code merged}
     * @param branch null once the change released its branch
     * @param headSha null until Entire records a commit for the branch
     * @param updatedAt the time this snapshot describes; ignore an event older than the state you hold
     */
    public record Change(
            String id,
            long number,
            @CheckForNull String title,
            @CheckForNull String state,
            @CheckForNull String branch,
            @CheckForNull String base,
            @CheckForNull String headSha,
            @CheckForNull Account author,
            @CheckForNull Instant createdAt,
            @CheckForNull Instant updatedAt,
            @CheckForNull Instant mergedAt) {}

    public record FieldChange(
            @CheckForNull String from, @CheckForNull String to) {}
}
