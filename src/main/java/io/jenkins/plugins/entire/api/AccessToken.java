package io.jenkins.plugins.entire.api;

import java.time.Instant;
import java.util.Map;

public record AccessToken(
        @SuppressWarnings("lgtm[jenkins/plaintext-storage]") String token,
        String username,
        Instant expiresAt,
        Map<String, String> permissions) {
    @Override
    public String toString() {
        return "AccessToken[username=" + username + ", expiresAt=" + expiresAt + ", permissions=" + permissions + "]";
    }
}
