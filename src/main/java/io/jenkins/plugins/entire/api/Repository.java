package io.jenkins.plugins.entire.api;

/**
 * @param apiBaseUrl the repository API origin of the {@code processing_primary} placement
 */
public record Repository(
        String id, String fullName, String path, String cloneUrl, String entireCloneUrl, String apiBaseUrl) {}
