package io.jenkins.plugins.entire.webhook;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;

import com.cloudbees.hudson.plugins.folder.Folder;
import com.cloudbees.plugins.credentials.Credentials;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.CredentialsStore;
import com.cloudbees.plugins.credentials.domains.Domain;
import com.cloudbees.plugins.credentials.domains.DomainRequirement;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.model.ItemGroup;
import hudson.model.Items;
import hudson.model.ModelObject;
import io.jenkins.plugins.entire.Ed25519KeyPair;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import io.jenkins.plugins.entire.webhook.ConfiguredInstallations.Installation;
import java.io.ByteArrayInputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.htmlunit.HttpMethod;
import org.htmlunit.WebRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestExtension;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.springframework.security.core.Authentication;

@WithJenkins
class ConfiguredInstallationsTest {
    private static final String SLUG = "jenkins-acme";
    private static final String INSTALLATION = "ins_01ABC";
    private static final String MOVED = "ins_02XYZ";

    private final TestClock clock = new TestClock(Instant.parse("2026-12-01T00:00:00Z"));
    private JenkinsRule r;

    @BeforeEach
    void setUp(JenkinsRule r) {
        this.r = r;
        cache().clock = clock;
        SilentProvider.CREDENTIALS.clear();
    }

    @Test
    void scansAgainOnlyOnceCredentialsMayHaveChanged() throws Exception {
        assertThat(configures(SLUG, INSTALLATION), is(false));
        int lookups = SilentProvider.LOOKUPS.get();

        assertThat(configures(SLUG, INSTALLATION), is(false));
        assertThat(configures(SLUG, INSTALLATION), is(false));
        assertThat(SilentProvider.LOOKUPS.get(), is(lookups));

        store(r.jenkins).addCredentials(Domain.global(), credentials("entire", SLUG, INSTALLATION));
        assertThat(configures(SLUG, INSTALLATION), is(true));
        assertThat(SilentProvider.LOOKUPS.get(), greaterThan(lookups));
    }

    @Test
    void followsConnectingAndEditingInTheSystemStore() throws Exception {
        followsConnectingAndEditing(store(r.jenkins));
    }

    @Test
    void followsConnectingAndEditingInAFolderStore() throws Exception {
        Folder parent = r.jenkins.createProject(Folder.class, "team");
        followsConnectingAndEditing(store(parent.createProject(Folder.class, "nested")));
    }

    private void followsConnectingAndEditing(CredentialsStore store) throws Exception {
        assertThat(configures(SLUG, INSTALLATION), is(false));
        EntirePluginCredentials created = credentials("entire", SLUG, INSTALLATION);
        store.addCredentials(Domain.global(), created);
        assertThat(configures(SLUG, INSTALLATION), is(true));

        Ed25519KeyPair key = Ed25519KeyPair.generate();
        EntirePluginCredentials reconnected =
                created.connectedTo(key, "https://us.auth.entire.io", SLUG, MOVED, "https://entire.com/manage");
        assertThat(store.updateCredentials(Domain.global(), created, reconnected), is(true));
        assertThat(configures(SLUG, INSTALLATION), is(false));
        assertThat(configures(SLUG, MOVED), is(true));

        assertThat(store.removeCredentials(Domain.global(), reconnected), is(true));
        assertThat(configures(SLUG, MOVED), is(false));
    }

    @Test
    void followsCredentialsAddedEditedAndDeletedOverHttpInTheSystemStore() throws Exception {
        followsHttpChanges(r.jenkins, "credentials/");
    }

    @Test
    void followsCredentialsAddedEditedAndDeletedOverHttpInAFolderStore() throws Exception {
        Folder folder = r.jenkins.createProject(Folder.class, "team");
        followsHttpChanges(folder, folder.getUrl() + "credentials/");
    }

    private void followsHttpChanges(ModelObject context, String credentialsUrl) throws Exception {
        String domain =
                credentialsUrl + "store/" + store(context).getStoreAction().getUrlName() + "/domain/_/";
        r.jenkins.setCrumbIssuer(null);
        try (JenkinsRule.WebClient wc = r.createWebClient()) {
            assertThat(configures(SLUG, INSTALLATION), is(false));
            post(wc, domain + "createCredentials", xml(credentials("entire", SLUG, INSTALLATION)));
            assertThat(configures(SLUG, INSTALLATION), is(true));

            post(wc, domain + "credential/entire/config.xml", xml(credentials("entire", SLUG, MOVED)));
            assertThat(configures(SLUG, INSTALLATION), is(false));
            assertThat(configures(SLUG, MOVED), is(true));

            post(wc, domain + "credential/entire/doDelete", null);
            assertThat(configures(SLUG, MOVED), is(false));
        }
    }

    @Test
    void followsFoldersCreatedAndDeleted() throws Exception {
        Folder folder = r.jenkins.createProject(Folder.class, "team");
        store(folder).addCredentials(Domain.global(), credentials("entire", SLUG, INSTALLATION));
        String config = folder.getConfigFile().asString();
        assertThat(configures(SLUG, INSTALLATION), is(true));

        folder.delete();
        assertThat(configures(SLUG, INSTALLATION), is(false));

        Folder restored = (Folder) r.jenkins.createProjectFromXML(
                "restored", new ByteArrayInputStream(config.getBytes(StandardCharsets.UTF_8)));
        assertThat(configures(SLUG, INSTALLATION), is(true));

        Folder copy = r.jenkins.copy(restored, "copy");
        restored.delete();
        assertThat(configures(SLUG, INSTALLATION), is(true));

        copy.delete();
        assertThat(configures(SLUG, INSTALLATION), is(false));
    }

    @Test
    void foldersKeepTheirInstallationsWhenMovedOrRenamed() throws Exception {
        Folder from = r.jenkins.createProject(Folder.class, "from");
        Folder to = r.jenkins.createProject(Folder.class, "to");
        Folder folder = from.createProject(Folder.class, "team");
        store(folder).addCredentials(Domain.global(), credentials("entire", SLUG, INSTALLATION));
        assertThat(configures(SLUG, INSTALLATION), is(true));

        folder.renameTo("renamed");
        assertThat(configures(SLUG, INSTALLATION), is(true));
        Folder moved = Items.move(folder, to);
        assertThat(configures(SLUG, INSTALLATION), is(true));

        moved.delete();
        assertThat(configures(SLUG, INSTALLATION), is(false));
    }

    @Test
    void findsACredentialAddedWithoutAnEventWhenADeliveryMissesIt() {
        Installation installation = new Installation(SLUG, INSTALLATION);
        assertThat(configures(SLUG, INSTALLATION), is(false));
        SilentProvider.CREDENTIALS.add(credentials("silent", SLUG, INSTALLATION));
        assertThat(configures(SLUG, INSTALLATION), is(false));

        assertThat(cache().find(found -> found.contains(installation)).contains(installation), is(false));
        clock.advance(ConfiguredInstallations.MISS_RESCAN_INTERVAL);
        assertThat(cache().find(found -> found.contains(installation)).contains(installation), is(true));
    }

    @Test
    void forgetsACredentialRemovedWithoutAnEventOnceTheScanIsOld() {
        SilentProvider.CREDENTIALS.add(credentials("silent", SLUG, INSTALLATION));
        assertThat(configures(SLUG, INSTALLATION), is(true));
        SilentProvider.CREDENTIALS.clear();
        assertThat(configures(SLUG, INSTALLATION), is(true));

        clock.advance(ConfiguredInstallations.MAX_AGE);
        assertThat(configures(SLUG, INSTALLATION), is(false));
    }

    private static ConfiguredInstallations cache() {
        return ConfiguredInstallations.get();
    }

    private static boolean configures(String slug, String installationId) {
        return cache().find(found -> true).contains(new Installation(slug, installationId));
    }

    static CredentialsStore store(ModelObject context) {
        for (CredentialsStore store : CredentialsProvider.lookupStores(context)) {
            if (store.getContext() == context) {
                return store;
            }
        }
        throw new AssertionError("no credentials store in " + context);
    }

    static EntirePluginCredentials credentials(String id, String slug, String installationId) {
        Ed25519KeyPair pair = Ed25519KeyPair.generate();
        EntirePluginCredentials credentials =
                new EntirePluginCredentials(CredentialsScope.GLOBAL, id, "", pair.getPrivateKey(), pair.getPublicKey());
        credentials.setCoreUrl("https://us.auth.entire.io");
        credentials.setPluginSlug(slug);
        credentials.setInstallationId(installationId);
        return credentials;
    }

    private static String xml(Credentials credentials) {
        return Items.XSTREAM2.toXML(credentials);
    }

    private void post(JenkinsRule.WebClient wc, String path, String xml) throws Exception {
        WebRequest request = new WebRequest(new URL(r.getURL(), path), HttpMethod.POST);
        if (xml != null) {
            request.setAdditionalHeader("Content-Type", "application/xml");
            request.setRequestBody(xml);
        }
        wc.getPage(request);
    }

    static final class TestClock extends Clock {
        private volatile Instant now;

        TestClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @TestExtension
    public static class SilentProvider extends CredentialsProvider {
        static final List<EntirePluginCredentials> CREDENTIALS = new CopyOnWriteArrayList<>();
        static final AtomicInteger LOOKUPS = new AtomicInteger();

        @NonNull
        @Override
        public <C extends Credentials> List<C> getCredentialsInItemGroup(
                @NonNull Class<C> type,
                ItemGroup itemGroup,
                Authentication authentication,
                @NonNull List<DomainRequirement> domainRequirements) {
            if (type != EntirePluginCredentials.class) {
                return List.of();
            }
            LOOKUPS.incrementAndGet();
            return CREDENTIALS.stream().map(type::cast).toList();
        }
    }
}
