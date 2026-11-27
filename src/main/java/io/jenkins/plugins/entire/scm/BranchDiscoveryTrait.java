package io.jenkins.plugins.entire.scm;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.util.ListBoxModel;
import jenkins.plugins.git.GitBranchSCMHead;
import jenkins.scm.api.SCMHead;
import jenkins.scm.api.SCMHeadCategory;
import jenkins.scm.api.SCMSource;
import jenkins.scm.api.trait.SCMHeadFilter;
import jenkins.scm.api.trait.SCMSourceContext;
import jenkins.scm.api.trait.SCMSourceRequest;
import jenkins.scm.api.trait.SCMSourceTrait;
import jenkins.scm.api.trait.SCMSourceTraitDescriptor;
import jenkins.scm.impl.trait.Discovery;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

public class BranchDiscoveryTrait extends SCMSourceTrait {
    public static final int EXCLUDE_TRAIL_CHANGE_BRANCHES = 1;
    public static final int ONLY_TRAIL_CHANGE_BRANCHES = 2;
    public static final int ALL_BRANCHES = 3;

    private final int strategyId;

    public BranchDiscoveryTrait() {
        this(EXCLUDE_TRAIL_CHANGE_BRANCHES);
    }

    @DataBoundConstructor
    public BranchDiscoveryTrait(int strategyId) {
        this.strategyId = strategyId;
    }

    public int getStrategyId() {
        return strategyId == ONLY_TRAIL_CHANGE_BRANCHES || strategyId == ALL_BRANCHES
                ? strategyId
                : EXCLUDE_TRAIL_CHANGE_BRANCHES;
    }

    @Override
    protected void decorateContext(SCMSourceContext<?, ?> context) {
        EntireSCMSourceContext entire = (EntireSCMSourceContext) context;
        entire.wantBranches(true);
        int strategy = getStrategyId();
        if (strategy != ALL_BRANCHES) {
            entire.wantTrailChangeBranches(true);
            entire.withFilter(new TrailChangeBranchFilter(strategy == EXCLUDE_TRAIL_CHANGE_BRANCHES));
        }
    }

    @Override
    public boolean includeCategory(@NonNull SCMHeadCategory category) {
        return category.isUncategorized();
    }

    static final class TrailChangeBranchFilter extends SCMHeadFilter {
        private final boolean excludeTrailChangeBranches;

        TrailChangeBranchFilter(boolean excludeTrailChangeBranches) {
            this.excludeTrailChangeBranches = excludeTrailChangeBranches;
        }

        @Override
        public boolean isExcluded(@NonNull SCMSourceRequest request, @NonNull SCMHead head) {
            if (!(head instanceof GitBranchSCMHead) || !(request instanceof EntireSCMSourceContext.Request entire)) {
                return false;
            }
            return entire.isTrailChangeBranch(head.getName()) == excludeTrailChangeBranches;
        }
    }

    @Extension
    @Discovery
    @Symbol("entireBranchDiscovery")
    public static class DescriptorImpl extends SCMSourceTraitDescriptor {
        @NonNull
        @Override
        public String getDisplayName() {
            return "Discover branches";
        }

        @Override
        public Class<? extends SCMSourceContext> getContextClass() {
            return EntireSCMSourceContext.class;
        }

        @Override
        public Class<? extends SCMSource> getSourceClass() {
            return EntireSCMSource.class;
        }

        public ListBoxModel doFillStrategyIdItems() {
            ListBoxModel items = new ListBoxModel();
            items.add("Exclude branches that are also filed as trail changes", "1");
            items.add("Only branches that are also filed as trail changes", "2");
            items.add("All branches", "3");
            return items;
        }
    }
}
