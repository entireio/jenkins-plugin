package io.jenkins.plugins.entire.connect;

import hudson.model.Item;
import hudson.model.ItemGroup;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import io.jenkins.plugins.entire.api.Repository;
import java.io.IOException;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.ModifiableTopLevelItemGroup;

public final class ConnectedPage {
    private static final Logger LOGGER = Logger.getLogger(ConnectedPage.class.getName());
    static final int SHOWN_REPOSITORIES = 10;

    private final EntireConnectAction.Place place;
    private final EntirePluginCredentials credentials;
    private final List<Repository> repositories;
    private final String problem;

    ConnectedPage(EntireConnectAction.Place place, EntirePluginCredentials credentials) {
        this.place = place;
        this.credentials = credentials;
        List<Repository> listed = null;
        String failure = null;
        try {
            listed = credentials.client().listRepositories();
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "Could not list the repositories of Entire credential " + credentials.getId(), e);
            failure = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = "Interrupted";
        }
        this.repositories = listed;
        this.problem = failure;
    }

    public EntirePluginCredentials getCredentials() {
        return credentials;
    }

    public String getContext() {
        return place.context();
    }

    public String getLocation() {
        return place.location();
    }

    /** @return the installation's repositories, or {@code null} when Jenkins could not list them */
    public List<Repository> getRepositories() {
        return repositories;
    }

    public List<Repository> getShownRepositories() {
        return repositories == null
                ? List.of()
                : repositories.subList(0, Math.min(SHOWN_REPOSITORIES, repositories.size()));
    }

    public String getProblem() {
        return problem;
    }

    public boolean isCanCreateJobs() {
        return place.contextObject() instanceof ModifiableTopLevelItemGroup
                && place.acl().hasPermission(Item.CREATE);
    }

    public String getFolderName() {
        ItemGroup<?> group = (ItemGroup<?>) place.contextObject();
        String name = credentials.getId();
        for (int n = 2; group.getItem(name) != null; n++) {
            name = credentials.getId() + "-" + n;
        }
        return name;
    }

    /** @return the New Item page of the folder, relative to the Jenkins root */
    public String getNewItemPath() {
        return place.contextObject() instanceof Item item ? item.getUrl() + "newJob" : "view/all/newJob";
    }

    public String reconnectPath() {
        return EntireConnectAction.path("", place.context(), credentials.getId());
    }
}
