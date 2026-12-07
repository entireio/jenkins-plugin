package io.jenkins.plugins.entire.connect;

import hudson.model.Item;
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
    private final boolean created;

    /** @param created whether the connection created the credential, rather than replacing its connection */
    ConnectedPage(EntireConnectAction.Place place, EntirePluginCredentials credentials, boolean created) {
        this.place = place;
        this.credentials = credentials;
        this.created = created;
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

    public boolean isCreated() {
        return created;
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

    public boolean isCanCreatePipelines() {
        return isCanCreateJobs() && EntireConnectAction.multibranchPipeline() != null;
    }

    public String reconnectPath() {
        return EntireConnectAction.path("", place.context(), credentials.getId());
    }
}
