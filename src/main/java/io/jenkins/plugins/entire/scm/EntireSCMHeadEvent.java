package io.jenkins.plugins.entire.scm;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.scm.SCM;
import java.util.Collections;
import java.util.Map;
import jenkins.plugins.git.AbstractGitSCMSource;
import jenkins.plugins.git.GitBranchSCMHead;
import jenkins.plugins.git.GitBranchSCMRevision;
import jenkins.scm.api.SCMHead;
import jenkins.scm.api.SCMHeadEvent;
import jenkins.scm.api.SCMHeadObserver;
import jenkins.scm.api.SCMNavigator;
import jenkins.scm.api.SCMRevision;
import jenkins.scm.api.SCMSource;

public class EntireSCMHeadEvent extends SCMHeadEvent<EntireSCMHeadEvent.Payload> {
    /**
     * @param changeNumber null for a branch event
     * @param sha null when the head is gone or not yet known
     */
    public record Payload(
            @NonNull String repositoryId,
            @NonNull String branch,
            @CheckForNull String sha,
            @CheckForNull Long changeNumber,
            @NonNull String base) {}

    EntireSCMHeadEvent(@NonNull Type type, @NonNull Payload payload, @CheckForNull String origin) {
        super(type, System.currentTimeMillis(), payload, origin);
    }

    public String getRepositoryId() {
        return getPayload().repositoryId();
    }

    @Override
    public boolean isMatch(@NonNull SCMNavigator navigator) {
        return navigator instanceof EntireSCMNavigator;
    }

    @NonNull
    @Override
    public String getSourceName() {
        return getPayload().repositoryId();
    }

    @NonNull
    @Override
    public Map<SCMHead, SCMRevision> heads(@NonNull SCMSource source) {
        Payload payload = getPayload();
        if (!(source instanceof EntireSCMSource entire)
                || !payload.repositoryId().equals(entire.getRepositoryId())) {
            return Collections.emptyMap();
        }
        EntireSCMSourceContext context =
                new EntireSCMSourceContext(null, SCMHeadObserver.none()).withTraits(entire.getTraits());
        String sha = getType() == Type.REMOVED ? null : payload.sha();
        Long changeNumber = payload.changeNumber();
        if (changeNumber == null) {
            if (!context.wantBranches()) {
                return Collections.emptyMap();
            }
            GitBranchSCMHead head = new GitBranchSCMHead(payload.branch());
            return Collections.singletonMap(head, sha == null ? null : new GitBranchSCMRevision(head, sha));
        }
        if (!context.wantTrailChanges()) {
            return Collections.emptyMap();
        }
        TrailChangeSCMHead head = new TrailChangeSCMHead(changeNumber, payload.branch(), payload.base(), null, null);
        return Collections.singletonMap(head, sha == null ? null : new AbstractGitSCMSource.SCMRevisionImpl(head, sha));
    }

    @Override
    public boolean isMatch(@NonNull SCM scm) {
        return false;
    }

    @Override
    public String description() {
        Payload payload = getPayload();
        return payload.changeNumber() == null
                ? "Entire branch " + payload.branch() + " in " + payload.repositoryId()
                : "Entire trail change " + payload.changeNumber() + " in " + payload.repositoryId();
    }
}
