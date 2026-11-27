package io.jenkins.plugins.entire.scm;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import jenkins.scm.api.SCMHeadCategory;
import jenkins.scm.api.SCMSource;
import jenkins.scm.api.trait.SCMSourceContext;
import jenkins.scm.api.trait.SCMSourceTrait;
import jenkins.scm.api.trait.SCMSourceTraitDescriptor;
import jenkins.scm.impl.trait.Discovery;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

public class BranchDiscoveryTrait extends SCMSourceTrait {
    @DataBoundConstructor
    public BranchDiscoveryTrait() {}

    @Override
    protected void decorateContext(SCMSourceContext<?, ?> context) {
        ((EntireSCMSourceContext) context).wantBranches(true);
    }

    @Override
    public boolean includeCategory(@NonNull SCMHeadCategory category) {
        return category.isUncategorized();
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
    }
}
