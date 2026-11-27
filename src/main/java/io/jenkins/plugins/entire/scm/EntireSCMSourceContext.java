package io.jenkins.plugins.entire.scm;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.model.TaskListener;
import java.util.Set;
import jenkins.scm.api.SCMHeadObserver;
import jenkins.scm.api.SCMSource;
import jenkins.scm.api.SCMSourceCriteria;
import jenkins.scm.api.trait.SCMSourceContext;
import jenkins.scm.api.trait.SCMSourceRequest;

public class EntireSCMSourceContext extends SCMSourceContext<EntireSCMSourceContext, EntireSCMSourceContext.Request> {
    private boolean wantBranches;
    private boolean wantTrailChanges;
    private boolean wantTrailChangeBranches;

    public EntireSCMSourceContext(@CheckForNull SCMSourceCriteria criteria, @NonNull SCMHeadObserver observer) {
        super(criteria, observer);
    }

    public boolean wantBranches() {
        return wantBranches;
    }

    public boolean wantTrailChanges() {
        return wantTrailChanges;
    }

    /** Whether branch discovery needs to know which branches have an open trail change. */
    public boolean wantTrailChangeBranches() {
        return wantTrailChangeBranches;
    }

    @NonNull
    public EntireSCMSourceContext wantTrailChangeBranches(boolean include) {
        wantTrailChangeBranches |= include;
        return this;
    }

    @NonNull
    public EntireSCMSourceContext wantBranches(boolean include) {
        wantBranches |= include;
        return this;
    }

    @NonNull
    public EntireSCMSourceContext wantTrailChanges(boolean include) {
        wantTrailChanges |= include;
        return this;
    }

    @NonNull
    @Override
    public Request newRequest(@NonNull SCMSource source, @CheckForNull TaskListener listener) {
        return new Request(source, this, listener);
    }

    public static class Request extends SCMSourceRequest {
        private Set<String> trailChangeBranches = Set.of();

        Request(SCMSource source, EntireSCMSourceContext context, TaskListener listener) {
            super(source, context, listener);
        }

        void setTrailChangeBranches(Set<String> branches) {
            trailChangeBranches = Set.copyOf(branches);
        }

        public boolean isTrailChangeBranch(String branch) {
            return trailChangeBranches.contains(branch);
        }
    }
}
