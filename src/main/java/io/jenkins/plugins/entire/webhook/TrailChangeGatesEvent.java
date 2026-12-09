package io.jenkins.plugins.entire.webhook;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import java.util.List;

/**
 * {@code trail.change.gates.updated}: a gate's status changed on a change's head commit.
 *
 * @param headSha the commit the result is for, which can lag the change's current head
 * @param version orders a change's gate events; ignore one lower than the highest you have handled
 * @param gates every enabled gate on the change at {@code headSha}
 */
public record TrailChangeGatesEvent(
        Delivery delivery,
        Repository repository,
        @CheckForNull Trail trail,
        String changeId,
        long changeNumber,
        @CheckForNull String headSha,
        long version,
        Gate gate,
        List<Gate> gates)
        implements EntireEvent {
    public TrailChangeGatesEvent {
        gates = List.copyOf(gates);
    }

    /**
     * @param type such as {@code checks} or {@code plugin}
     * @param status {@code pending}, {@code passed}, {@code failed}, {@code error} or {@code skipped}
     * @param previousStatus null when there is no earlier result, and always null in {@link #gates()}
     */
    public record Gate(
            @CheckForNull String type,

            @CheckForNull @SuppressWarnings("lgtm[jenkins/plaintext-storage]")
            String key,

            @CheckForNull String status,
            @CheckForNull String previousStatus,
            boolean blocking) {}
}
