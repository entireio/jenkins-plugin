package io.jenkins.plugins.entire;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.impl.BaseStandardCredentials;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.util.Secret;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

public class EntirePluginCredentials extends BaseStandardCredentials {
    private final Ed25519KeyPair keyPair;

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
    }
}
