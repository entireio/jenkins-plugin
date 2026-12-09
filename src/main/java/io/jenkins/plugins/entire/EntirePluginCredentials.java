package io.jenkins.plugins.entire;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.impl.BaseStandardCredentials;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.ProxyConfiguration;
import hudson.Util;
import hudson.util.FormValidation;
import hudson.util.Secret;
import io.jenkins.plugins.entire.api.EntireClient;
import io.jenkins.plugins.entire.connect.EntireConnectAction;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;

public class EntirePluginCredentials extends BaseStandardCredentials {
    private static final long serialVersionUID = 1L;

    private final Ed25519KeyPair keyPair;
    private String coreUrl;
    private String pluginSlug;
    private String installationId;
    private String manageUrl;
    private transient volatile EntireClient client;

    @DataBoundConstructor
    public EntirePluginCredentials(
            CredentialsScope scope, String id, String description, Secret privateKey, String publicKey) {
        super(scope, id, description);
        this.keyPair = Ed25519KeyPair.of(privateKey, publicKey);
    }

    public Secret getPrivateKey() {
        return keyPair.getPrivateKey();
    }

    public String getPublicKey() {
        return keyPair.getPublicKey();
    }

    public String getCoreUrl() {
        return coreUrl;
    }

    @DataBoundSetter
    public void setCoreUrl(String coreUrl) {
        String trimmed = Util.fixEmptyAndTrim(coreUrl);
        this.coreUrl = trimmed == null ? null : trimmed.replaceAll("/+$", "");
        client = null;
    }

    public String getPluginSlug() {
        return pluginSlug;
    }

    @DataBoundSetter
    public void setPluginSlug(String pluginSlug) {
        this.pluginSlug = Util.fixEmptyAndTrim(pluginSlug);
        client = null;
    }

    public String getInstallationId() {
        return installationId;
    }

    @DataBoundSetter
    public void setInstallationId(String installationId) {
        this.installationId = Util.fixEmptyAndTrim(installationId);
        client = null;
    }

    /** @return the installation's page in Entire, or {@code null} */
    public String getManageUrl() {
        return manageUrl;
    }

    @DataBoundSetter
    public void setManageUrl(String manageUrl) {
        String url = Util.fixEmptyAndTrim(manageUrl);
        try {
            URI uri = url == null ? null : new URI(url);
            this.manageUrl = uri != null
                            && ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
                            && uri.getHost() != null
                    ? url
                    : null;
        } catch (URISyntaxException e) {
            this.manageUrl = null;
        }
    }

    public boolean isConnected() {
        return coreUrl != null && pluginSlug != null && installationId != null;
    }

    /**
     * A copy of this credential that acts as the given installation with the given key.
     *
     * @param manageUrl the installation's page in Entire, or {@code null}
     */
    public EntirePluginCredentials connectedTo(
            Ed25519KeyPair keyPair, String coreUrl, String pluginSlug, String installationId, String manageUrl) {
        EntirePluginCredentials connected = new EntirePluginCredentials(
                getScope(), getId(), getDescription(), keyPair.getPrivateKey(), keyPair.getPublicKey());
        connected.setCoreUrl(coreUrl);
        connected.setPluginSlug(pluginSlug);
        connected.setInstallationId(installationId);
        connected.setManageUrl(manageUrl);
        return connected;
    }

    /**
     * @throws IllegalStateException if the Core URL, plugin slug or installation ID is not set yet
     */
    public EntireClient client() {
        EntireClient current = client;
        if (current == null) {
            if (!isConnected()) {
                throw new IllegalStateException(
                        "Credential " + getId() + " needs a Core URL, plugin slug and installation ID");
            }
            current = new EntireClient(
                    URI.create(coreUrl),
                    pluginSlug,
                    installationId,
                    keyPair.toPrivateKey(),
                    ProxyConfiguration.newHttpClient(),
                    Clock.systemUTC());
            client = current;
        }
        return current;
    }

    @Extension
    @Symbol("entirePluginKey")
    public static class DescriptorImpl extends BaseStandardCredentialsDescriptor {
        @NonNull
        @Override
        public String getDisplayName() {
            return "Entire plugin key";
        }

        public Ed25519KeyPair generateKeyPair() {
            return Ed25519KeyPair.generate();
        }

        public String connectPagePath(Object store, EntirePluginCredentials instance) {
            return EntireConnectAction.pagePath(store, instance);
        }

        public String newConnectionPath(Object store) {
            return EntireConnectAction.newConnectionPath(store);
        }

        @SuppressWarnings({"lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
        public FormValidation doCheckCoreUrl(@QueryParameter String value) {
            String url = Util.fixEmptyAndTrim(value);
            if (url == null) {
                return FormValidation.ok();
            }
            try {
                URI uri = new URI(url);
                if (!"https".equals(uri.getScheme()) || uri.getHost() == null) {
                    return FormValidation.error("Use an https:// URL such as https://us.auth.entire.io");
                }
            } catch (URISyntaxException e) {
                return FormValidation.error("Not a valid URL");
            }
            return FormValidation.ok();
        }
    }
}
