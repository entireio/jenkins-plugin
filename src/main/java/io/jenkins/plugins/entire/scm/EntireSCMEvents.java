package io.jenkins.plugins.entire.scm;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Util;
import jenkins.scm.api.SCMEvent;
import jenkins.scm.api.SCMHeadEvent;
import org.eclipse.jgit.lib.Constants;

/** Tells Multibranch Pipelines and Organization Folders about Entire webhook deliveries. */
public final class EntireSCMEvents {
    private static final String ORIGIN = "Entire";

    private EntireSCMEvents() {}

    /**
     * For a {@code ref.created}, {@code ref.updated} or {@code ref.deleted} delivery.
     *
     * @param ref the full ref name; tags and Entire's reserved {@code refs/heads/entire/} branches are ignored
     * @param sha the {@code after} object ID
     * @return whether an event was fired
     */
    public static boolean fireRef(
            @NonNull SCMEvent.Type type, @NonNull String repositoryId, @NonNull String ref, @CheckForNull String sha) {
        if (!ref.startsWith(Constants.R_HEADS)) {
            return false;
        }
        String branch = ref.substring(Constants.R_HEADS.length());
        if (branch.isEmpty() || branch.startsWith("entire/")) {
            return false;
        }
        fire(type, new EntireSCMHeadEvent.Payload(repositoryId, branch, objectId(sha), null, ""));
        return true;
    }

    /**
     * For a {@code trail.change.*} delivery. Pass {@link SCMEvent.Type#CREATED} for opened or reopened changes,
     * {@link SCMEvent.Type#UPDATED} for updated ones, and {@link SCMEvent.Type#REMOVED} for closed or merged ones.
     *
     * @param number the change's number within its repository
     * @return whether an event was fired; not when a change that is still open has no branch
     */
    public static boolean fireTrailChange(
            @NonNull SCMEvent.Type type,
            @NonNull String repositoryId,
            long number,
            @CheckForNull String branch,
            @CheckForNull String base,
            @CheckForNull String headSha) {
        if (Util.fixEmpty(branch) == null && type != SCMEvent.Type.REMOVED) {
            return false;
        }
        fire(
                type,
                new EntireSCMHeadEvent.Payload(
                        repositoryId, Util.fixNull(branch), objectId(headSha), number, Util.fixNull(base)));
        return true;
    }

    private static void fire(SCMEvent.Type type, EntireSCMHeadEvent.Payload payload) {
        SCMHeadEvent.fireNow(new EntireSCMHeadEvent(type, payload, ORIGIN));
    }

    @CheckForNull
    private static String objectId(@CheckForNull String sha) {
        return sha == null || sha.isEmpty() || sha.chars().allMatch(c -> c == '0') ? null : sha;
    }
}
