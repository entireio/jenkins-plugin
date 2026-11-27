package io.jenkins.plugins.entire.checks;

import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.model.Item;
import hudson.model.Job;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.security.ACL;
import io.jenkins.plugins.checks.api.ChecksPublisher;
import io.jenkins.plugins.checks.api.ChecksPublisherFactory;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import jenkins.branch.MultiBranchProject;
import jenkins.model.Jenkins;

/**
 * Sends checks to Entire for builds an {@link EntireCheckTargetResolver} claims. Each build is one attempt of a
 * check suite keyed by its job, or by its multibranch project, and each named check is a run in that suite.
 */
@Extension
public class EntireChecksPublisherFactory extends ChecksPublisherFactory {
    @Override
    protected Optional<ChecksPublisher> createPublisher(Run<?, ?> run, TaskListener listener) {
        return EntireCheckTargetResolver.find(run)
                .map(target -> new EntireChecksPublisher(
                        target,
                        suite(run.getParent(), run.getNumber(), detailsUrl(run)),
                        () -> CredentialsProvider.findCredentialById(
                                target.credentialsId(), EntirePluginCredentials.class, run),
                        listener,
                        Clock.systemUTC()));
    }

    @Override
    protected Optional<ChecksPublisher> createPublisher(Job<?, ?> job, TaskListener listener) {
        return EntireCheckTargetResolver.find(job)
                .map(target -> new EntireChecksPublisher(
                        target,
                        suite(job, job.getNextBuildNumber(), null),
                        () -> CredentialsMatchers.firstOrNull(
                                CredentialsProvider.lookupCredentialsInItem(
                                        EntirePluginCredentials.class, job, ACL.SYSTEM2, List.of()),
                                CredentialsMatchers.withId(target.credentialsId())),
                        listener,
                        Clock.systemUTC()));
    }

    static CheckSuite suite(Job<?, ?> job, int buildNumber, @CheckForNull String detailsUrl) {
        Item owner = job.getParent() instanceof MultiBranchProject<?, ?> project ? project : job;
        return new CheckSuite(
                CheckRunRequest.key(owner.getFullName()),
                owner.getFullDisplayName(),
                job.getFullName() + "#" + buildNumber,
                detailsUrl);
    }

    @CheckForNull
    private static String detailsUrl(Run<?, ?> run) {
        String root = Jenkins.get().getRootUrl();
        return root == null ? null : CheckRunRequest.httpsUrl(root + run.getUrl());
    }
}
