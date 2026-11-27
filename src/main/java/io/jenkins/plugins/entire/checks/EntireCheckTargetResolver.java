package io.jenkins.plugins.entire.checks;

import hudson.ExtensionList;
import hudson.ExtensionPoint;
import hudson.model.Job;
import hudson.model.Run;
import java.util.Optional;

/**
 * Tells the Entire checks publisher which repository, commit and credentials a build reports to. The first resolver
 * that claims a build wins; builds no resolver claims are not reported to Entire.
 */
public abstract class EntireCheckTargetResolver implements ExtensionPoint {
    public abstract Optional<EntireCheckTarget> resolve(Run<?, ?> run);

    /** For checks published before a build starts, such as the queued build status. */
    public Optional<EntireCheckTarget> resolve(Job<?, ?> job) {
        return Optional.empty();
    }

    /**
     * Whether this job's builds report to Entire, which turns on the build status check for it. Override this when
     * {@link #resolve(Job)} can't name a commit but builds of the job will.
     */
    public boolean isApplicable(Job<?, ?> job) {
        return resolve(job).isPresent();
    }

    static Optional<EntireCheckTarget> find(Run<?, ?> run) {
        return ExtensionList.lookup(EntireCheckTargetResolver.class).stream()
                .map(resolver -> resolver.resolve(run))
                .flatMap(Optional::stream)
                .findFirst();
    }

    static Optional<EntireCheckTarget> find(Job<?, ?> job) {
        return ExtensionList.lookup(EntireCheckTargetResolver.class).stream()
                .map(resolver -> resolver.resolve(job))
                .flatMap(Optional::stream)
                .findFirst();
    }

    static boolean applies(Job<?, ?> job) {
        return ExtensionList.lookup(EntireCheckTargetResolver.class).stream()
                .anyMatch(resolver -> resolver.isApplicable(job));
    }
}
