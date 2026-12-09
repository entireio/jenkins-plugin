package io.jenkins.plugins.entire.checks;

import edu.umd.cs.findbugs.annotations.CheckForNull;

/**
 * @param externalId identifies the attempt: one build
 */
record CheckSuite(
        @SuppressWarnings("lgtm[jenkins/plaintext-storage]") String key,
        String name,
        String externalId,
        @CheckForNull String detailsUrl) {}
