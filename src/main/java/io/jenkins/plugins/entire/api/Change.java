package io.jenkins.plugins.entire.api;

/**
 * One repository branch's share of a trail, numbered within the repository.
 *
 * @param status {@code draft}, {@code open}, {@code closed} or {@code merged}
 * @param branch null when the change no longer tracks a branch
 */
public record Change(String id, long number, String title, String status, String branch, String base, String url) {}
