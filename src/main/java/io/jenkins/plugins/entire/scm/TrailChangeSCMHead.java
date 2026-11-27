package io.jenkins.plugins.entire.scm;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import jenkins.plugins.git.GitBranchSCMHead;
import jenkins.scm.api.SCMHead;
import jenkins.scm.api.SCMHeadOrigin;
import jenkins.scm.api.mixin.ChangeRequestCheckoutStrategy;
import jenkins.scm.api.mixin.ChangeRequestSCMHead2;

/** A trail change, built from the head of its branch in the same repository. */
public class TrailChangeSCMHead extends SCMHead implements ChangeRequestSCMHead2 {
    private static final long serialVersionUID = 1L;

    private final long number;
    private final String branch;
    private final String base;
    private final String title;
    private final String url;

    public TrailChangeSCMHead(
            long number, @NonNull String branch, @NonNull String base, @CheckForNull String title, String url) {
        super(name(number));
        this.number = number;
        this.branch = branch;
        this.base = base;
        this.title = title;
        this.url = url;
    }

    static String name(long number) {
        return "CHANGE-" + number;
    }

    public long getNumber() {
        return number;
    }

    public String getBranch() {
        return branch;
    }

    @CheckForNull
    public String getTitle() {
        return title;
    }

    @CheckForNull
    public String getUrl() {
        return url;
    }

    @NonNull
    @Override
    public String getId() {
        return Long.toString(number);
    }

    @NonNull
    @Override
    public SCMHead getTarget() {
        return new GitBranchSCMHead(base);
    }

    @NonNull
    @Override
    public ChangeRequestCheckoutStrategy getCheckoutStrategy() {
        return ChangeRequestCheckoutStrategy.HEAD;
    }

    @NonNull
    @Override
    public String getOriginName() {
        return branch;
    }

    @NonNull
    @Override
    public SCMHeadOrigin getOrigin() {
        return SCMHeadOrigin.DEFAULT;
    }

    @NonNull
    @Override
    public String getPronoun() {
        return "Trail change";
    }
}
