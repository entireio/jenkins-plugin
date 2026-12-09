package io.jenkins.plugins.entire.connect;

import com.cloudbees.hudson.plugins.folder.Folder;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.Action;
import java.util.Collection;
import java.util.List;
import jenkins.model.TransientActionFactory;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.HttpResponses;

/** Connects to Entire with a credential in a folder, for that folder's jobs. */
public final class FolderConnectAction implements Action {
    private final Folder folder;

    FolderConnectAction(Folder folder) {
        this.folder = folder;
    }

    @Override
    public String getIconFileName() {
        return "symbol-link";
    }

    @Override
    public String getDisplayName() {
        return "Connect to Entire";
    }

    @Override
    public String getUrlName() {
        return EntireConnectAction.URL_NAME;
    }

    @SuppressWarnings("lgtm[jenkins/csrf]")
    public HttpResponse doIndex() {
        folder.checkPermission(CredentialsProvider.CREATE);
        return HttpResponses.redirectViaContextPath("/" + EntireConnectAction.path("", folder.getFullName(), null));
    }

    @Extension
    public static final class Factory extends TransientActionFactory<Folder> {
        @Override
        public Class<Folder> type() {
            return Folder.class;
        }

        @NonNull
        @Override
        public Collection<? extends Action> createFor(@NonNull Folder folder) {
            return folder.hasPermission(CredentialsProvider.CREATE)
                    ? List.of(new FolderConnectAction(folder))
                    : List.of();
        }
    }
}
