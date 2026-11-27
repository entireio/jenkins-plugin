package io.jenkins.plugins.entire.api;

/**
 * @param type {@code blob}, {@code tree} or {@code commit}
 * @param mode the git file mode, such as {@code 100644} or {@code 120000}
 */
public record TreeEntry(String path, String type, String mode) {}
