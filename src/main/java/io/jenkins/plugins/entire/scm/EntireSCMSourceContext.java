package io.jenkins.plugins.entire.scm;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.model.TaskListener;
import jenkins.scm.api.SCMHeadObserver;
import jenkins.scm.api.SCMSource;
import jenkins.scm.api.SCMSourceCriteria;
import jenkins.scm.api.trait.SCMSourceContext;
import jenkins.scm.api.trait.SCMSourceRequest;

public class EntireSCMSourceContext extends SCMSourceContext<EntireSCMSourceContext, EntireSCMSourceContext.Request> {
    private boolean wantBranches;
    private boolean wantTrailChanges;

    public EntireSCMSourceContext(@CheckForNull SCMSourceCriteria criteria, @NonNull SCMHeadObserver observer) {
        super(criteria, observer);
    }

    public boolean wantBranches() {
        return wantBranches;
    }

    public boolean wantTrailChanges() {
        return wantTrailChanges;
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
        Request(SCMSource source, EntireSCMSourceContext context, TaskListener listener) {
            super(source, context, listener);
        }
    }
}
