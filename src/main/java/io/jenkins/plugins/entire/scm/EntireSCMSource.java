package io.jenkins.plugins.entire.scm;

import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.cloudbees.plugins.credentials.common.StandardUsernameCredentials;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.EnvVars;
import hudson.Extension;
import hudson.Util;
import hudson.model.Action;
import hudson.model.Item;
import hudson.model.TaskListener;
import hudson.plugins.git.GitException;
import hudson.plugins.git.GitTool;
import hudson.security.ACL;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import io.jenkins.plugins.entire.api.Change;
import io.jenkins.plugins.entire.api.EntireClient;
import io.jenkins.plugins.entire.api.Repository;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import jenkins.model.Jenkins;
import jenkins.plugins.git.AbstractGitSCMSource;
import jenkins.plugins.git.GitBranchSCMHead;
import jenkins.plugins.git.GitBranchSCMRevision;
import jenkins.plugins.git.GitSCMBuilder;
import jenkins.scm.api.SCMHead;
import jenkins.scm.api.SCMHeadCategory;
import jenkins.scm.api.SCMHeadEvent;
import jenkins.scm.api.SCMHeadObserver;
import jenkins.scm.api.SCMRevision;
import jenkins.scm.api.SCMSourceCriteria;
import jenkins.scm.api.SCMSourceDescriptor;
import jenkins.scm.api.SCMSourceEvent;
import jenkins.scm.api.metadata.ObjectMetadataAction;
import jenkins.scm.api.trait.SCMSourceRequest;
import jenkins.scm.api.trait.SCMSourceTrait;
import jenkins.scm.api.trait.SCMSourceTraitDescriptor;
import jenkins.scm.impl.ChangeRequestSCMHeadCategory;
import jenkins.scm.impl.UncategorizedSCMHeadCategory;
import jenkins.scm.impl.form.NamedArrayList;
import jenkins.scm.impl.trait.Discovery;
import jenkins.scm.impl.trait.Selection;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.jenkinsci.Symbol;
import org.jenkinsci.plugins.gitclient.Git;
import org.jenkinsci.plugins.gitclient.GitClient;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/** One Entire repository, read through an installation of the Entire plugin and checked out with git. */
public class EntireSCMSource extends AbstractGitSCMSource {
    private static final Logger LOGGER = Logger.getLogger(EntireSCMSource.class.getName());
    private static final List<String> OPEN_CHANGE_STATUSES = List.of("open", "draft");
    private static final String RESERVED_BRANCH_PREFIX = "entire/";

    private final String credentialsId;
    private final String repositoryId;
    private List<SCMSourceTrait> traits = defaultTraits();
    private transient volatile Repository repository;

    @DataBoundConstructor
    public EntireSCMSource(String credentialsId, String repositoryId) {
        this.credentialsId = Util.fixEmptyAndTrim(credentialsId);
        this.repositoryId = Util.fixEmptyAndTrim(repositoryId);
    }

    static List<SCMSourceTrait> defaultTraits() {
        return new ArrayList<>(List.of(new BranchDiscoveryTrait(), new TrailChangeDiscoveryTrait()));
    }

    /** The ID of the {@link EntirePluginCredentials}, which also names this repository's checkout credentials. */
    @Override
    public String getCredentialsId() {
        return credentialsId;
    }

    public String getRepositoryId() {
        return repositoryId;
    }

    @NonNull
    @Override
    public List<SCMSourceTrait> getTraits() {
        return Collections.unmodifiableList(traits);
    }

    @DataBoundSetter
    public void setTraits(@CheckForNull List<SCMSourceTrait> traits) {
        this.traits = new ArrayList<>(Util.fixNull(traits));
    }

    @Override
    public String getRemote() {
        Repository current = repository;
        if (current != null) {
            return current.cloneUrl();
        }
        try {
            return resolveRepository(pluginCredentials()).cloneUrl();
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while looking up Entire repository " + repositoryId, e);
        }
    }

    @CheckForNull
    @Override
    protected StandardUsernameCredentials getCredentials() {
        return repositoryCredentials();
    }

    @CheckForNull
    EntireRepositoryCredentials repositoryCredentials() {
        if (repositoryId == null) {
            return null;
        }
        EntirePluginCredentials plugin = lookupPluginCredentials(getOwner(), credentialsId);
        return plugin == null ? null : new EntireRepositoryCredentials(plugin, repositoryId);
    }

    @CheckForNull
    static EntirePluginCredentials lookupPluginCredentials(@CheckForNull Item context, @CheckForNull String id) {
        if (id == null) {
            return null;
        }
        return CredentialsProvider.findCredentialByIdInItem(
                id, EntirePluginCredentials.class, context, ACL.SYSTEM2, List.of());
    }

    private EntirePluginCredentials pluginCredentials() throws IOException {
        EntirePluginCredentials plugin = lookupPluginCredentials(getOwner(), credentialsId);
        if (plugin == null) {
            throw new IOException("No Entire plugin key credentials with ID " + credentialsId);
        }
        return plugin;
    }

    private Repository resolveRepository(EntirePluginCredentials plugin) throws IOException, InterruptedException {
        for (Repository candidate : plugin.client().listRepositories()) {
            if (candidate.id().equals(repositoryId)) {
                repository = candidate;
                return candidate;
            }
        }
        throw new IOException(
                "Repository " + repositoryId + " is not in the Entire installation of credentials " + credentialsId);
    }

    @Override
    protected void retrieve(
            @CheckForNull SCMSourceCriteria criteria,
            @NonNull SCMHeadObserver observer,
            @CheckForNull SCMHeadEvent<?> event,
            @NonNull TaskListener listener)
            throws IOException, InterruptedException {
        EntireSCMSourceContext context = new EntireSCMSourceContext(criteria, observer).withTraits(getTraits());
        EntirePluginCredentials plugin = pluginCredentials();
        Repository repo = resolveRepository(plugin);
        EntireClient client = plugin.client();
        try (EntireSCMSourceContext.Request request = context.newRequest(this, listener)) {
            Set<SCMHead> includes = observer.getIncludes();
            boolean discoverBranches = context.wantBranches() && mayInclude(includes, GitBranchSCMHead.class);
            boolean discoverChanges = context.wantTrailChanges() && mayInclude(includes, TrailChangeSCMHead.class);
            List<Change> changes = List.of();
            if (discoverChanges || (discoverBranches && context.wantTrailChangeBranches())) {
                listener.getLogger().println("Listing open trail changes...");
                changes = client.listChanges(repo, OPEN_CHANGE_STATUSES);
                request.setTrailChangeBranches(changes.stream()
                        .map(Change::branch)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet()));
            }
            listener.getLogger().println("Listing branches of " + repo.fullName() + "...");
            Map<String, String> branches =
                    branches(repo, new EntireRepositoryCredentials(plugin, repositoryId), null, listener);
            if (discoverBranches) {
                for (Map.Entry<String, String> branch : branches.entrySet()) {
                    GitBranchSCMHead head = new GitBranchSCMHead(branch.getKey());
                    if (request.process(
                            head,
                            new GitBranchSCMRevision(head, branch.getValue()),
                            (h, revision) -> new EntireSCMProbe(client, repo, h.getName(), revision.getHash()),
                            witness(listener))) {
                        return;
                    }
                }
                listener.getLogger().format("Processed %d branches%n", branches.size());
            }
            if (discoverChanges) {
                for (Change change : changes) {
                    String sha = change.branch() == null ? null : branches.get(change.branch());
                    if (sha == null) {
                        listener.getLogger()
                                .format(
                                        "  Skipping trail change %d: branch %s not found%n",
                                        change.number(), change.branch());
                        continue;
                    }
                    TrailChangeSCMHead head = new TrailChangeSCMHead(
                            change.number(), change.branch(), change.base(), change.title(), change.url());
                    if (request.process(
                            head,
                            new SCMRevisionImpl(head, sha),
                            (h, revision) -> new EntireSCMProbe(client, repo, h.getName(), revision.getHash()),
                            witness(listener))) {
                        return;
                    }
                }
                listener.getLogger().format("Processed %d trail changes%n", changes.size());
            }
        }
    }

    private static boolean mayInclude(@CheckForNull Set<SCMHead> includes, Class<? extends SCMHead> type) {
        return includes == null || includes.stream().anyMatch(type::isInstance);
    }

    @SuppressWarnings("rawtypes")
    private static SCMSourceRequest.Witness witness(TaskListener listener) {
        return (head, revision, isMatch) -> listener.getLogger()
                .format("  %s %s%n", head.getName(), isMatch ? "met criteria" : "does not meet criteria");
    }

    @CheckForNull
    @Override
    protected SCMRevision retrieve(@NonNull SCMHead head, @NonNull TaskListener listener)
            throws IOException, InterruptedException {
        String branch;
        if (head instanceof TrailChangeSCMHead change) {
            branch = change.getBranch();
        } else if (head instanceof GitBranchSCMHead) {
            branch = head.getName();
        } else {
            return super.retrieve(head, listener);
        }
        EntirePluginCredentials plugin = pluginCredentials();
        Repository repo = resolveRepository(plugin);
        String sha = branches(
                        repo,
                        new EntireRepositoryCredentials(plugin, repositoryId),
                        Constants.R_HEADS + branch,
                        listener)
                .get(branch);
        if (sha == null) {
            return null;
        }
        return head instanceof GitBranchSCMHead branchHead
                ? new GitBranchSCMRevision(branchHead, sha)
                : new SCMRevisionImpl(head, sha);
    }

    private Map<String, String> branches(
            Repository repo,
            StandardUsernameCredentials credentials,
            @CheckForNull String pattern,
            TaskListener listener)
            throws IOException, InterruptedException {
        Git git = Git.with(listener, new EnvVars(EnvVars.masterEnvVars));
        GitTool tool = resolveGitTool(null, listener);
        if (tool != null) {
            git.using(tool.getGitExe());
        }
        GitClient client = git.getClient();
        client.addDefaultCredentials(credentials);
        Map<String, ObjectId> refs;
        try {
            refs = client.getRemoteReferences(repo.cloneUrl(), pattern, true, false);
        } catch (GitException e) {
            throw new IOException(e);
        }
        Map<String, String> branches = new TreeMap<>();
        for (Map.Entry<String, ObjectId> ref : refs.entrySet()) {
            String name = ref.getKey().startsWith(Constants.R_HEADS)
                    ? ref.getKey().substring(Constants.R_HEADS.length())
                    : ref.getKey();
            if (!name.startsWith(RESERVED_BRANCH_PREFIX)) {
                branches.put(name, ref.getValue().name());
            }
        }
        return branches;
    }

    @Override
    protected GitSCMBuilder<?> newBuilder(@NonNull SCMHead head, @CheckForNull SCMRevision revision) {
        GitSCMBuilder<?> builder = super.newBuilder(head, revision);
        if (head instanceof TrailChangeSCMHead change) {
            builder.withRefSpec("+" + Constants.R_HEADS + change.getBranch() + ":" + Constants.R_REMOTES
                    + REF_SPEC_REMOTE_NAME_PLACEHOLDER_STR + "/" + head.getName());
        }
        return builder;
    }

    @NonNull
    @Override
    protected List<Action> retrieveActions(@CheckForNull SCMSourceEvent event, @NonNull TaskListener listener)
            throws IOException, InterruptedException {
        List<Action> actions = new ArrayList<>(super.retrieveActions(event, listener));
        Repository current = repository;
        if (current != null) {
            actions.add(new ObjectMetadataAction(current.fullName(), null, null));
        }
        return actions;
    }

    @NonNull
    @Override
    protected List<Action> retrieveActions(
            @NonNull SCMHead head, @CheckForNull SCMHeadEvent event, @NonNull TaskListener listener)
            throws IOException, InterruptedException {
        List<Action> actions = new ArrayList<>(super.retrieveActions(head, event, listener));
        if (head instanceof TrailChangeSCMHead change) {
            actions.add(new ObjectMetadataAction(change.getTitle(), null, change.getUrl()));
        }
        return actions;
    }

    @Extension
    @Symbol("entire")
    public static class DescriptorImpl extends SCMSourceDescriptor {
        @NonNull
        @Override
        public String getDisplayName() {
            return "Entire";
        }

        public ListBoxModel doFillCredentialsIdItems(
                @AncestorInPath Item context, @QueryParameter String credentialsId) {
            return pluginCredentialsItems(context, credentialsId);
        }

        @POST
        public ListBoxModel doFillRepositoryIdItems(
                @AncestorInPath Item context,
                @QueryParameter String credentialsId,
                @QueryParameter String repositoryId) {
            ListBoxModel result = new ListBoxModel();
            if (context == null
                    ? !Jenkins.get().hasPermission(Jenkins.ADMINISTER)
                    : !context.hasPermission(Item.CONFIGURE)) {
                return result;
            }
            EntirePluginCredentials plugin = lookupPluginCredentials(context, Util.fixEmptyAndTrim(credentialsId));
            if (plugin != null) {
                try {
                    for (Repository repo : plugin.client().listRepositories()) {
                        result.add(new ListBoxModel.Option(
                                repo.fullName(), repo.id(), repo.id().equals(repositoryId)));
                    }
                } catch (IOException | RuntimeException e) {
                    LOGGER.log(Level.FINE, "Could not list Entire repositories", e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (Util.fixEmpty(repositoryId) != null && result.stream().noneMatch(o -> o.value.equals(repositoryId))) {
                result.add(new ListBoxModel.Option(repositoryId, repositoryId, true));
            }
            return result;
        }

        public List<NamedArrayList<? extends SCMSourceTraitDescriptor>> getTraitsDescriptorLists() {
            List<SCMSourceTraitDescriptor> all =
                    SCMSourceTrait._for(this, EntireSCMSourceContext.class, GitSCMBuilder.class);
            List<NamedArrayList<? extends SCMSourceTraitDescriptor>> result = new ArrayList<>();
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

        public List<SCMSourceTrait> getTraitsDefaults() {
            return defaultTraits();
        }

        @NonNull
        @Override
        protected SCMHeadCategory[] createCategories() {
            return new SCMHeadCategory[] {
                UncategorizedSCMHeadCategory.DEFAULT,
                new ChangeRequestSCMHeadCategory(Messages._EntireSCMSource_trailChanges())
            };
        }
    }

    static ListBoxModel pluginCredentialsItems(@CheckForNull Item context, @CheckForNull String credentialsId) {
        StandardListBoxModel result = new StandardListBoxModel();
        if (context == null
                ? !Jenkins.get().hasPermission(Jenkins.ADMINISTER)
                : !context.hasPermission(Item.EXTENDED_READ) && !context.hasPermission(CredentialsProvider.USE_ITEM)) {
            return result.includeCurrentValue(Util.fixNull(credentialsId));
        }
        result.includeEmptyValue()
                .includeMatchingAs(
                        ACL.SYSTEM2, context, EntirePluginCredentials.class, List.of(), CredentialsMatchers.always())
                .includeCurrentValue(Util.fixNull(credentialsId));
        return result;
    }
}
