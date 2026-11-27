package io.jenkins.plugins.entire.scm;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.CredentialsSnapshotTaker;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import com.cloudbees.plugins.credentials.impl.BaseStandardCredentials;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.util.Secret;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;

/**
 * Git credentials for one repository: {@code x-access-token} and an installation token minted for that repository
 * alone. Never stored; {@link EntireRepositoryCredentialsProvider} offers them to the jobs of an {@link
 * EntireSCMSource}, under the ID of the source's {@link EntirePluginCredentials}.
 */
public class EntireRepositoryCredentials extends BaseStandardCredentials
        implements StandardUsernamePasswordCredentials {
    private static final long serialVersionUID = 1L;
    static final String USERNAME = "x-access-token";
    static final Duration AGENT_MINIMUM_VALIDITY = Duration.ofMinutes(30);

    private final String repositoryId;
    // Transient so that the plugin's private key can never be serialized along with these credentials.
    private final transient EntirePluginCredentials plugin;
    private final Secret token;

    EntireRepositoryCredentials(@NonNull EntirePluginCredentials plugin, @NonNull String repositoryId) {
        super(CredentialsScope.GLOBAL, plugin.getId(), "Entire installation token for " + repositoryId);
        this.repositoryId = repositoryId;
        this.plugin = plugin;
        this.token = null;
    }

    private EntireRepositoryCredentials(EntireRepositoryCredentials credentials, Secret token) {
        super(credentials.getScope(), credentials.getId(), credentials.getDescription());
        this.repositoryId = credentials.repositoryId;
        this.plugin = null;
        this.token = token;
    }

    public String getRepositoryId() {
        return repositoryId;
    }

    @NonNull
    @Override
    public String getUsername() {
        return USERNAME;
    }

    @Override
    public boolean isUsernameSecret() {
        return false;
    }

    @NonNull
    @Override
    public Secret getPassword() {
        return token != null ? token : mint(Duration.ZERO);
    }

    private Secret mint(Duration minimumValidity) {
        if (plugin == null) {
            throw new IllegalStateException(
                    "Entire credentials " + getId() + " can only mint tokens on the controller");
        }
        try {
            return Secret.fromString(plugin.client()
                    .accessToken(repositoryId, Map.of("contents", "read"), minimumValidity)
                    .token());
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Could not mint an Entire token for " + repositoryId + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while minting an Entire token for " + repositoryId, e);
        }
    }

    @Extension
    public static class DescriptorImpl extends BaseStandardCredentialsDescriptor {
        @NonNull
        @Override
        public String getDisplayName() {
            return "Entire repository token";
        }

        @Override
        public boolean isApplicable(CredentialsProvider provider) {
            return provider instanceof EntireRepositoryCredentialsProvider;
        }
    }

    @Extension
    public static class SnapshotTaker extends CredentialsSnapshotTaker<EntireRepositoryCredentials> {
        @Override
        public Class<EntireRepositoryCredentials> type() {
            return EntireRepositoryCredentials.class;
        }

        @Override
        public EntireRepositoryCredentials snapshot(EntireRepositoryCredentials credentials) {
            Secret token = credentials.token != null ? credentials.token : credentials.mint(AGENT_MINIMUM_VALIDITY);
            return new EntireRepositoryCredentials(credentials, token);
        }
    }
}
