package io.jenkins.plugins.entire.connect;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.ManagementLink;
import hudson.security.Permission;

@Extension
public class EntireManagementLink extends ManagementLink {
    @Override
    public String getIconFileName() {
        return "symbol-link";
    }

    @Override
    public String getDisplayName() {
        return "Connect to Entire";
    }

    @Override
    public String getDescription() {
        return "Connect this Jenkins to an Entire project and add the credential its jobs use.";
    }

    @Override
    public String getUrlName() {
        return EntireConnectAction.URL_NAME;
    }

    @NonNull
    @Override
    public Permission getRequiredPermission() {
        return CredentialsProvider.CREATE;
    }

    @NonNull
    @Override
    public Category getCategory() {
        return Category.CONFIGURATION;
    }
}
