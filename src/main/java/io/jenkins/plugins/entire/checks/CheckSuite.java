package io.jenkins.plugins.entire.checks;

import edu.umd.cs.findbugs.annotations.CheckForNull;

/**
 * @param externalId identifies the attempt: one build
 */
record CheckSuite(
        String key,
        String name,
        String externalId,
        @CheckForNull String detailsUrl) {}
