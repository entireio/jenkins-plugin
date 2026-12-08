package io.jenkins.plugins.entire.scm;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import hudson.ExtensionList;
import hudson.model.Result;
import hudson.plugins.git.GitSCM;
import io.jenkins.plugins.entire.checks.EntireCheckTarget;
import io.jenkins.plugins.entire.webhook.EntireEvent;
import io.jenkins.plugins.entire.webhook.RefEvent;
import java.io.File;
import java.nio.file.Path;
import java.util.Optional;
import jenkins.branch.BranchSource;
import jenkins.scm.api.SCMEvent;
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
class EntireGlueTest {
    private static final String JENKINSFILE = "node { checkout scm }\n";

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
        entire.add("repo_1", "acme/api", repository);
        entire.addChange("repo_1", 3, "feature", "main");
    }

    @AfterEach
    void stop() {
        GitSCM.ALLOW_LOCAL_CHECKOUT = false;
        entire.close();
    }

    @Test
    void mapsDeliveryTypesToScmEvents() {
        assertThat(EntireWebhookTrigger.type("ref.created"), is(Optional.of(SCMEvent.Type.CREATED)));
        assertThat(EntireWebhookTrigger.type("ref.updated"), is(Optional.of(SCMEvent.Type.UPDATED)));
        assertThat(EntireWebhookTrigger.type("ref.deleted"), is(Optional.of(SCMEvent.Type.REMOVED)));
        assertThat(EntireWebhookTrigger.type("trail.change.reopened"), is(Optional.of(SCMEvent.Type.CREATED)));
        assertThat(EntireWebhookTrigger.type("trail.change.merged"), is(Optional.of(SCMEvent.Type.REMOVED)));
        assertThat(EntireWebhookTrigger.type("trail.change.gates.updated"), is(Optional.empty()));
    }

    @Test
    void checksReportToTheBuiltCommitAndBranchAndAWebhookRefEventDiscoversANewBranch(JenkinsRule r) throws Exception {
        entire.register();
        WorkflowMultiBranchProject project = project(r);
        EntireSCMCheckTargetResolver resolver = ExtensionList.lookupSingleton(EntireSCMCheckTargetResolver.class);

        assertThat(
                resolver.resolve(lastBuild(r, project, "main")),
                is(Optional.of(
                        new EntireCheckTarget(FakeEntire.CREDENTIALS_ID, "repo_1", repository.sha("main"), "main"))));
        assertThat(
                resolver.resolve(lastBuild(r, project, "CHANGE-3")),
                is(Optional.of(new EntireCheckTarget(
                        FakeEntire.CREDENTIALS_ID, "repo_1", repository.sha("feature"), "feature"))));
        assertThat(resolver.isApplicable(project.getItem("main")), is(true));
        assertThat(resolver.isApplicable(r.createProject(WorkflowJob.class, "standalone")), is(false));
        assertThat(project.getItem("hotfix"), nullValue());

        String sha = repository.write("hotfix", "fix.txt", "fix");
        ExtensionList.lookupSingleton(EntireWebhookTrigger.class).onEvent(refCreated("refs/heads/hotfix", sha));

        long deadline = System.currentTimeMillis() + 60_000;
        while (project.getItem("hotfix") == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        r.waitUntilNoActivity();
        WorkflowRun hotfix = lastBuild(r, project, "hotfix");
        r.assertLogContains(sha, hotfix);
        assertThat(
                resolver.resolve(hotfix),
                is(Optional.of(new EntireCheckTarget(FakeEntire.CREDENTIALS_ID, "repo_1", sha, "hotfix"))));
    }

    private static WorkflowMultiBranchProject project(JenkinsRule r) throws Exception {
        r.jenkins.setQuietPeriod(0);
        WorkflowMultiBranchProject project = r.jenkins.createProject(WorkflowMultiBranchProject.class, "api");
        project.getSourcesList().add(new BranchSource(new EntireSCMSource(FakeEntire.CREDENTIALS_ID, "repo_1")));
        project.scheduleBuild2(0).getFuture().get();
        r.waitUntilNoActivity();
        return project;
    }

    private static WorkflowRun lastBuild(JenkinsRule r, WorkflowMultiBranchProject project, String name)
            throws Exception {
        WorkflowJob job = project.getItem(name);
        assertThat(name, job, notNullValue());
        WorkflowRun run = job.getLastBuild();
        assertThat(name, run, notNullValue());
        r.assertBuildStatus(Result.SUCCESS, r.waitForCompletion(run));
        return run;
    }

    private static RefEvent refCreated(String ref, String sha) {
        EntireEvent.Delivery delivery = new EntireEvent.Delivery(
                "dlv_1", "jenkins-acme", "ins_01ABC", null, null, "evt_1", "ref.created", null);
        EntireEvent.Repository repository = new EntireEvent.Repository("repo_1", null, "main", null, null);
        return new RefEvent(delivery, repository, ref, "0".repeat(40), sha, false, null, null);
    }
}
