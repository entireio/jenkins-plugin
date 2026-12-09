package io.jenkins.plugins.entire.scm;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.AbortException;
import hudson.Extension;
import hudson.Util;
import hudson.model.Item;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import io.jenkins.plugins.entire.api.Repository;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import jenkins.model.Jenkins;
import jenkins.plugins.git.GitSCMBuilder;
import jenkins.scm.api.SCMHeadEvent;
import jenkins.scm.api.SCMNavigator;
import jenkins.scm.api.SCMNavigatorDescriptor;
import jenkins.scm.api.SCMSourceCategory;
import jenkins.scm.api.SCMSourceDescriptor;
import jenkins.scm.api.SCMSourceObserver;
import jenkins.scm.api.trait.SCMNavigatorContext;
import jenkins.scm.api.trait.SCMNavigatorRequest;
import jenkins.scm.api.trait.SCMNavigatorTrait;
import jenkins.scm.api.trait.SCMNavigatorTraitDescriptor;
import jenkins.scm.api.trait.SCMSourceTrait;
import jenkins.scm.api.trait.SCMTrait;
import jenkins.scm.api.trait.SCMTraitDescriptor;
import jenkins.scm.impl.UncategorizedSCMSourceCategory;
import jenkins.scm.impl.form.NamedArrayList;
import jenkins.scm.impl.trait.Discovery;
import jenkins.scm.impl.trait.Selection;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/** Every repository of one Entire plugin installation. */
public class EntireSCMNavigator extends SCMNavigator {
    private final String credentialsId;
    private List<SCMTrait<? extends SCMTrait<?>>> traits = new ArrayList<>(EntireSCMSource.defaultTraits());

    @DataBoundConstructor
    public EntireSCMNavigator(String credentialsId) {
        this.credentialsId = Util.fixEmptyAndTrim(credentialsId);
    }

    public String getCredentialsId() {
        return credentialsId;
    }

    @NonNull
    public List<SCMTrait<? extends SCMTrait<?>>> getTraits() {
        return Collections.unmodifiableList(traits);
    }

    @DataBoundSetter
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void setTraits(@CheckForNull SCMTrait[] traits) {
        List<SCMTrait<? extends SCMTrait<?>>> list = new ArrayList<>();
        if (traits != null) {
            for (SCMTrait trait : traits) {
                list.add(trait);
            }
        }
        this.traits = list;
    }

    @NonNull
    @Override
    protected String id() {
        return "entire::" + credentialsId;
    }

    @Override
    public void visitSources(@NonNull SCMSourceObserver observer) throws IOException, InterruptedException {
        visit(observer, null);
    }

    @Override
    public void visitSources(@NonNull SCMSourceObserver observer, @NonNull SCMHeadEvent<?> event)
            throws IOException, InterruptedException {
        if (event instanceof EntireSCMHeadEvent entire) {
            visit(observer, entire.getRepositoryId());
        } else {
            super.visitSources(observer, event);
        }
    }

    private void visit(SCMSourceObserver observer, @CheckForNull String onlyRepositoryId)
            throws IOException, InterruptedException {
        EntirePluginCredentials plugin = EntireSCMSource.lookupPluginCredentials(observer.getContext(), credentialsId);
        if (plugin == null) {
            throw new AbortException("No Entire plugin key credentials with ID " + credentialsId);
        }
        List<Repository> repositories = plugin.client().listRepositories();
        observer.getListener().getLogger().format("Found %d Entire repositories%n", repositories.size());
        try (Request request = new Context().withTraits(traits).newRequest(this, observer)) {
            for (Repository repository : repositories) {
                if (onlyRepositoryId != null && !onlyRepositoryId.equals(repository.id())) {
                    continue;
                }
                if (request.process(projectName(repository), name -> source(repository, request), null)) {
                    return;
                }
            }
        }
    }

    static String projectName(Repository repository) {
        return repository.fullName() != null ? repository.fullName() : repository.id();
    }

    private EntireSCMSource source(Repository repository, Request request) {
        EntireSCMSource source = new EntireSCMSource(credentialsId, repository.id());
        source.setId(id() + "::" + repository.id());
        source.setTraits(request.traits());
        return source;
    }

    static class Context extends SCMNavigatorContext<Context, Request> {
        @NonNull
        @Override
        public Request newRequest(@NonNull SCMNavigator navigator, @NonNull SCMSourceObserver observer) {
            return new Request(navigator, this, observer);
        }
    }

    static class Request extends SCMNavigatorRequest {
        Request(SCMNavigator navigator, Context context, SCMSourceObserver observer) {
            super(navigator, context, observer);
        }
    }

    @Extension
    @Symbol("entire")
    public static class DescriptorImpl extends SCMNavigatorDescriptor {
        @NonNull
        @Override
        public String getDisplayName() {
            return "Entire installation";
        }

        @NonNull
        @Override
        public String getDescription() {
            return "Scans every repository an installation of your Entire plugin covers.";
        }

        @POST
        public ListBoxModel doFillCredentialsIdItems(
                @AncestorInPath Item context, @QueryParameter String credentialsId) {
            return EntireSCMSource.pluginCredentialsItems(context, credentialsId);
        }

        public List<NamedArrayList<? extends SCMTraitDescriptor<?>>> getTraitsDescriptorLists() {
            SCMSourceDescriptor sourceDescriptor =
                    Jenkins.get().getDescriptorByType(EntireSCMSource.DescriptorImpl.class);
            List<SCMTraitDescriptor<?>> all = new ArrayList<>();
            all.addAll(SCMNavigatorTrait._for(this, Context.class, null));
            all.addAll(SCMSourceTrait._for(sourceDescriptor, EntireSCMSourceContext.class, GitSCMBuilder.class));
            List<NamedArrayList<? extends SCMTraitDescriptor<?>>> result = new ArrayList<>();
            NamedArrayList.select(all, "Repositories", d -> d instanceof SCMNavigatorTraitDescriptor, true, result);
            NamedArrayList.select(
                    all,
                    "Within repository",
                    NamedArrayList.anyOf(
                            NamedArrayList.withAnnotation(Discovery.class),
                            NamedArrayList.withAnnotation(Selection.class)),
                    true,
                    result);
            NamedArrayList.select(all, "Additional", null, true, result);
            return result;
        }

        public List<SCMTrait<? extends SCMTrait<?>>> getTraitsDefaults() {
            return new ArrayList<>(EntireSCMSource.defaultTraits());
        }

        @NonNull
        @Override
        protected SCMSourceCategory[] createCategories() {
            return new SCMSourceCategory[] {UncategorizedSCMSourceCategory.DEFAULT};
        }
    }
}
