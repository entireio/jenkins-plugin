package io.jenkins.plugins.entire.scm;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import hudson.model.Result;
import hudson.model.TaskListener;
import hudson.plugins.git.GitSCM;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import jenkins.branch.BranchSource;
import jenkins.model.Jenkins;
import jenkins.plugins.git.AbstractGitSCMSource;
import jenkins.plugins.git.GitBranchSCMHead;
import jenkins.scm.api.SCMEvent;
import jenkins.scm.api.SCMFile;
import jenkins.scm.api.SCMHead;
import jenkins.scm.api.SCMHeadObserver;
import jenkins.scm.api.SCMRevision;
import jenkins.scm.api.SCMSourceCriteria;
import jenkins.scm.api.mixin.ChangeRequestCheckoutStrategy;
import jenkins.scm.api.trait.SCMSourceTrait;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class EntireSCMSourceTest {
    private static final String JENKINSFILE = """
            node {
              checkout scm
              echo "Built ${env.BRANCH_NAME} from ${env.CHANGE_BRANCH ?: '-'} into ${env.CHANGE_TARGET ?: '-'}"
            }
            """;
    private static final SCMSourceCriteria HAS_JENKINSFILE =
            (probe, listener) -> probe.stat("Jenkinsfile").getType() == SCMFile.Type.REGULAR_FILE;

    @TempDir
    Path tmp;

    private FakeEntire entire;
    private SampleRepository repository;

    @BeforeEach
    void start() throws Exception {
        GitSCM.ALLOW_LOCAL_CHECKOUT = true;
        entire = new FakeEntire();
        repository = new SampleRepository(new File(tmp.toFile(), "api"));
        repository.write("main", "Jenkinsfile", JENKINSFILE);
        repository.write("feature", "src/feature.txt", "feature");
        repository.write("main", "README.md", "readme");
        repository.delete("docs", "Jenkinsfile");
        repository.write("main", "README.md", "main");
        repository.write("entire/checkpoints/v1", "checkpoint.json", "{}");
        repository.write("main", "README.md", "main again");
        entire.add("repo_1", "acme/api", repository);
        entire.addChange("repo_1", 3, "feature", "main");
        entire.addChange("repo_1", 4, "gone", "main");
    }

    @AfterEach
    void stop() {
        GitSCM.ALLOW_LOCAL_CHECKOUT = false;
        entire.close();
    }

    @Test
    void discoversBranchesAndTrailChangesThatHaveAJenkinsfile(JenkinsRule r) throws Exception {
        entire.register();
        EntireSCMSource source = new EntireSCMSource(FakeEntire.CREDENTIALS_ID, "repo_1");

        Map<String, SCMRevision> heads = new TreeMap<>();
        SCMHeadObserver.Collector collector =
                source.fetch(HAS_JENKINSFILE, SCMHeadObserver.collect(), TaskListener.NULL);
        collector.result().forEach((head, revision) -> heads.put(head.getName(), revision));

        assertThat(heads.keySet(), containsInAnyOrder("main", "CHANGE-3"));
        assertThat(hash(heads.get("main")), is(repository.sha("main")));
        assertThat(hash(heads.get("CHANGE-3")), is(repository.sha("feature")));
        TrailChangeSCMHead change = (TrailChangeSCMHead) heads.get("CHANGE-3").getHead();
        assertThat(change.getId(), is("3"));
        assertThat(change.getOriginName(), is("feature"));
        assertThat(change.getTarget(), is(new GitBranchSCMHead("main")));
        assertThat(change.getCheckoutStrategy(), is(ChangeRequestCheckoutStrategy.HEAD));
        assertThat(change.getTitle(), is("Change 3"));
        assertThat(entire.mints, everyItem(is("repo_1 {\"contents\":\"read\"}")));
    }

    @Test
    void theBranchStrategyDecidesWhetherTrailChangeBranchesAreBuilt(JenkinsRule r) throws Exception {
        entire.register();

        assertThat(
                headNames(new BranchDiscoveryTrait(), new TrailChangeDiscoveryTrait()),
                containsInAnyOrder("main", "CHANGE-3"));
        assertThat(
                headNames(
                        new BranchDiscoveryTrait(BranchDiscoveryTrait.ONLY_TRAIL_CHANGE_BRANCHES),
                        new TrailChangeDiscoveryTrait()),
                containsInAnyOrder("feature", "CHANGE-3"));
        assertThat(
                headNames(new BranchDiscoveryTrait(BranchDiscoveryTrait.ALL_BRANCHES), new TrailChangeDiscoveryTrait()),
                containsInAnyOrder("main", "feature", "CHANGE-3"));
        assertThat(headNames(new BranchDiscoveryTrait()), containsInAnyOrder("main"));
    }

    @Test
    void configurationsSavedWithoutAStrategyExcludeTrailChangeBranches(JenkinsRule r) {
        BranchDiscoveryTrait trait = (BranchDiscoveryTrait)
                Jenkins.XSTREAM2.fromXML("<io.jenkins.plugins.entire.scm.BranchDiscoveryTrait/>");

        assertThat(trait.getStrategyId(), is(BranchDiscoveryTrait.EXCLUDE_TRAIL_CHANGE_BRANCHES));
    }

    @Test
    void refEventsForATrailChangeBranchDoNotAddABranchJob(JenkinsRule r) throws Exception {
        r.jenkins.setQuietPeriod(0);
        entire.register();
        WorkflowMultiBranchProject project = r.jenkins.createProject(WorkflowMultiBranchProject.class, "api");
        project.getSourcesList().add(new BranchSource(new EntireSCMSource(FakeEntire.CREDENTIALS_ID, "repo_1")));
        project.scheduleBuild2(0).getFuture().get();
        r.waitUntilNoActivity();
        WorkflowRun change = build(r, project, "CHANGE-3");

        String sha = repository.write("feature", "src/feature.txt", "feature, again");
        assertThat(EntireSCMEvents.fireRef(SCMEvent.Type.UPDATED, "repo_1", "refs/heads/feature", sha), is(true));
        assertThat(
                EntireSCMEvents.fireTrailChange(SCMEvent.Type.UPDATED, "repo_1", 3, "feature", "main", sha), is(true));

        long deadline = System.currentTimeMillis() + 60_000;
        while (project.getItem("CHANGE-3").getLastBuild().getNumber() == change.getNumber()
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        r.waitUntilNoActivity();
        r.assertLogContains(sha, build(r, project, "CHANGE-3"));
        assertThat(project.getItem("feature"), nullValue());
    }

    private Set<String> headNames(SCMSourceTrait... traits) throws Exception {
        EntireSCMSource source = new EntireSCMSource(FakeEntire.CREDENTIALS_ID, "repo_1");
        source.setTraits(List.of(traits));
        Set<String> names = new TreeSet<>();
        source.fetch(HAS_JENKINSFILE, SCMHeadObserver.collect(), TaskListener.NULL)
                .result()
                .keySet()
                .forEach(head -> names.add(head.getName()));
        return names;
    }

    @Test
    void retrievesOneHead(JenkinsRule r) throws Exception {
        entire.register();
        EntireSCMSource source = new EntireSCMSource(FakeEntire.CREDENTIALS_ID, "repo_1");

        assertThat(hash(source.fetch(new GitBranchSCMHead("docs"), TaskListener.NULL)), is(repository.sha("docs")));
        assertThat(
                hash(source.fetch(new TrailChangeSCMHead(3, "feature", "main", null, null), TaskListener.NULL)),
                is(repository.sha("feature")));
        assertThat(source.fetch(new GitBranchSCMHead("missing"), TaskListener.NULL), nullValue());

        String release = repository.write("release/1.0", "release.txt", "1.0");
        repository.write("release/1x0", "release.txt", "1x0");
        repository.write("release/1.0.1", "release.txt", "1.0.1");
        assertThat(hash(source.fetch(new GitBranchSCMHead("release/1.0"), TaskListener.NULL)), is(release));
    }

    @Test
    void multibranchProjectBuildsBranchesAndTrailChanges(JenkinsRule r) throws Exception {
        r.jenkins.setQuietPeriod(0);
        entire.register();
        WorkflowMultiBranchProject project = r.jenkins.createProject(WorkflowMultiBranchProject.class, "api");
        project.getSourcesList().add(new BranchSource(new EntireSCMSource(FakeEntire.CREDENTIALS_ID, "repo_1")));

        project.scheduleBuild2(0).getFuture().get();
        r.waitUntilNoActivity();

        assertThat(project.getItem("docs"), nullValue());
        assertThat(project.getItem("entire/checkpoints/v1"), nullValue());
        assertThat(project.getItem("CHANGE-4"), nullValue());
        WorkflowRun main = build(r, project, "main");
        r.assertLogContains("Built main from - into -", main);
        r.assertLogContains("using credential " + FakeEntire.CREDENTIALS_ID, main);
        WorkflowRun change = build(r, project, "CHANGE-3");
        r.assertLogContains("Built CHANGE-3 from feature into main", change);
        r.assertLogContains(repository.sha("feature"), change);

        StandardUsernamePasswordCredentials checkout = CredentialsProvider.findCredentialById(
                FakeEntire.CREDENTIALS_ID, StandardUsernamePasswordCredentials.class, change);
        assertThat(checkout, instanceOf(EntireRepositoryCredentials.class));
        assertThat(checkout.getUsername(), is("x-access-token"));
        assertThat(checkout.getPassword().getPlainText(), is(FakeEntire.token("repo_1")));
    }

    @Test
    void refEventsDiscoverNewBranches(JenkinsRule r) throws Exception {
        r.jenkins.setQuietPeriod(0);
        entire.register();
        WorkflowMultiBranchProject project = r.jenkins.createProject(WorkflowMultiBranchProject.class, "api");
        project.getSourcesList().add(new BranchSource(new EntireSCMSource(FakeEntire.CREDENTIALS_ID, "repo_1")));
        project.scheduleBuild2(0).getFuture().get();
        r.waitUntilNoActivity();
        assertThat(project.getItem("hotfix"), nullValue());

        String sha = repository.write("hotfix", "fix.txt", "fix");
        assertThat(EntireSCMEvents.fireRef(SCMEvent.Type.CREATED, "repo_1", "refs/heads/hotfix", sha), is(true));

        long deadline = System.currentTimeMillis() + 60_000;
        while (project.getItem("hotfix") == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        r.waitUntilNoActivity();
        WorkflowRun hotfix = build(r, project, "hotfix");
        r.assertLogContains(sha, hotfix);
    }

    @Test
    void eventsOnlyNameBranchesAndChangesOfTheirRepository(JenkinsRule r) {
        assertThat(EntireSCMEvents.fireRef(SCMEvent.Type.CREATED, "repo_1", "refs/tags/v1", "abc"), is(false));
        assertThat(
                EntireSCMEvents.fireRef(SCMEvent.Type.UPDATED, "repo_1", "refs/heads/entire/checkpoints/v1", "abc"),
                is(false));
        assertThat(EntireSCMEvents.fireTrailChange(SCMEvent.Type.CREATED, "repo_1", 5, null, "main", null), is(false));

        EntireSCMSource source = new EntireSCMSource(FakeEntire.CREDENTIALS_ID, "repo_1");
        EntireSCMHeadEvent push = new EntireSCMHeadEvent(
                SCMEvent.Type.UPDATED, new EntireSCMHeadEvent.Payload("repo_1", "main", "abc", null, ""), "test");
        Map<SCMHead, SCMRevision> heads = push.heads(source);
        assertThat(heads.size(), is(1));
        assertThat(hash(heads.get(new GitBranchSCMHead("main"))), is("abc"));
        assertThat(
                push.heads(new EntireSCMSource(FakeEntire.CREDENTIALS_ID, "repo_2"))
                        .isEmpty(),
                is(true));
        assertThat(push.isMatch(new EntireSCMNavigator(FakeEntire.CREDENTIALS_ID)), is(true));

        EntireSCMHeadEvent closed = new EntireSCMHeadEvent(
                SCMEvent.Type.REMOVED, new EntireSCMHeadEvent.Payload("repo_1", "feature", "abc", 3L, "main"), "test");
        Map<SCMHead, SCMRevision> changes = closed.heads(source);
        assertThat(changes.keySet().iterator().next().getName(), is("CHANGE-3"));
        assertThat(changes.values().iterator().next(), nullValue());

        source.setTraits(List.of(new BranchDiscoveryTrait()));
        assertThat(closed.heads(source).isEmpty(), is(true));
    }

    private static WorkflowRun build(JenkinsRule r, WorkflowMultiBranchProject project, String name) throws Exception {
        WorkflowJob job = project.getItem(name);
        assertThat(name, job, notNullValue());
        WorkflowRun run = job.getLastBuild();
        assertThat(name, run, notNullValue());
        r.assertBuildStatus(Result.SUCCESS, r.waitForCompletion(run));
        return run;
    }

    private static String hash(SCMRevision revision) {
        return ((AbstractGitSCMSource.SCMRevisionImpl) revision).getHash();
    }
}
