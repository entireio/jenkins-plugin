package io.jenkins.plugins.entire.scm;

import hudson.Extension;
import hudson.model.Job;
import hudson.model.Run;
import io.jenkins.plugins.entire.checks.EntireCheckTarget;
import io.jenkins.plugins.entire.checks.EntireCheckTargetResolver;
import java.util.Optional;
import jenkins.plugins.git.AbstractGitSCMSource;
import jenkins.scm.api.SCMHead;
import jenkins.scm.api.SCMRevision;
import jenkins.scm.api.SCMRevisionAction;
import jenkins.scm.api.SCMSource;

/** Reports builds of {@link EntireSCMSource} jobs to the commit they built. */
@Extension
public class EntireSCMCheckTargetResolver extends EntireCheckTargetResolver {
    @Override
    public Optional<EntireCheckTarget> resolve(Run<?, ?> run) {
        EntireSCMSource source = source(run.getParent());
        if (source == null) {
            return Optional.empty();
        }
        SCMRevision revision = SCMRevisionAction.getRevision(source, run);
        String credentialsId = source.getCredentialsId();
        String repositoryId = source.getRepositoryId();
        if (!(revision instanceof AbstractGitSCMSource.SCMRevisionImpl git)
                || credentialsId == null
                || repositoryId == null) {
            return Optional.empty();
        }
        return Optional.of(
                new EntireCheckTarget(credentialsId, repositoryId, git.getHash(), branch(revision.getHead())));
    }

    @Override
    public boolean isApplicable(Job<?, ?> job) {
        return source(job) != null;
    }

    private static EntireSCMSource source(Job<?, ?> job) {
        return SCMSource.SourceByItem.findSource(job) instanceof EntireSCMSource entire ? entire : null;
    }

    private static String branch(SCMHead head) {
        return head instanceof TrailChangeSCMHead change ? change.getBranch() : head.getName();
    }
}
