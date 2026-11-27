package io.jenkins.plugins.entire.webhook;

import edu.umd.cs.findbugs.annotations.CheckForNull;

/**
 * {@code ref.created}, {@code ref.updated} or {@code ref.deleted}: a branch or tag changed.
 *
 * @param ref a full ref such as {@code refs/heads/main} or {@code refs/tags/v1}
 * @param before all zeros on {@code ref.created}
 * @param after all zeros on {@code ref.deleted}; build this rather than the branch's current head
 * @param commit the {@code after} commit, or null on deletion or when Entire did not read it
 */
public record RefEvent(
        Delivery delivery,
        Repository repository,
        String ref,
        String before,
        String after,
        boolean forced,
        @CheckForNull Account pusher,
        @CheckForNull Commit commit)
        implements EntireEvent {
    private static final String BRANCH_PREFIX = "refs/heads/";
    private static final String TAG_PREFIX = "refs/tags/";

    public static boolean isZero(String sha) {
        return sha != null && !sha.isEmpty() && sha.chars().allMatch(c -> c == '0');
    }

    public boolean isDeletion() {
        return isZero(after);
    }

    public boolean isCreation() {
        return isZero(before);
    }

    public boolean isBranch() {
        return ref.startsWith(BRANCH_PREFIX);
    }

    public boolean isTag() {
        return ref.startsWith(TAG_PREFIX);
    }

    @CheckForNull
    public String branchName() {
        return isBranch() ? ref.substring(BRANCH_PREFIX.length()) : null;
    }

    @CheckForNull
    public String tagName() {
        return isTag() ? ref.substring(TAG_PREFIX.length()) : null;
    }
}
