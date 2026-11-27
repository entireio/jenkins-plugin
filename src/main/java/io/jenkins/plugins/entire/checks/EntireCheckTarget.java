package io.jenkins.plugins.entire.checks;

import java.util.Objects;

/**
 * Where to report a build's checks on Entire.
 *
 * @param credentialsId the ID of the {@link io.jenkins.plugins.entire.EntirePluginCredentials} to report with
 * @param repositoryId the repository's public {@code repo_} ID from the installation's repository list
 * @param headSha the full commit SHA, 40 or 64 characters
 * @param branch the branch being built; a leading {@code refs/heads/} is removed
 */
public record EntireCheckTarget(String credentialsId, String repositoryId, String headSha, String branch) {
    public EntireCheckTarget {
        Objects.requireNonNull(credentialsId, "credentialsId");
        Objects.requireNonNull(repositoryId, "repositoryId");
        Objects.requireNonNull(headSha, "headSha");
        branch = Objects.requireNonNull(branch, "branch").replaceFirst("^refs/heads/", "");
    }
}
