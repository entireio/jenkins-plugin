package io.jenkins.plugins.entire.scm;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardCredentials;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class EntireRepositoryCredentialsTest {
    private FakeEntire entire;

    @BeforeEach
    void start() throws Exception {
        entire = new FakeEntire();
    }

    @AfterEach
    void stop() {
        entire.close();
    }

    @Test
    void mintsARepositoryScopedTokenOnTheController(JenkinsRule r) throws Exception {
        EntireRepositoryCredentials credentials = new EntireRepositoryCredentials(entire.register(), "repo_1");

        assertThat(credentials.getId(), is(FakeEntire.CREDENTIALS_ID));
        assertThat(credentials.getUsername(), is("x-access-token"));
        assertThat(credentials.getPassword().getPlainText(), is(FakeEntire.token("repo_1")));
        assertThat(entire.mints, is(List.of("repo_1 {\"contents\":\"read\"}")));
    }

    @Test
    void agentSnapshotsCarryOnlyTheToken(JenkinsRule r) throws Exception {
        EntirePluginCredentials plugin = entire.register();
        EntireRepositoryCredentials live = new EntireRepositoryCredentials(plugin, "repo_1");

        StandardCredentials snapshot = CredentialsProvider.snapshot(StandardCredentials.class, live);

        assertThat(snapshot, instanceOf(StandardUsernamePasswordCredentials.class));
        byte[] serialized = serialize(snapshot);
        assertNoPrivateKey(serialized);
        assertNoPrivateKey(Jenkins.XSTREAM2.toXML(snapshot).getBytes(StandardCharsets.UTF_8));
        assertNoPrivateKey(serialize(live));

        StandardUsernamePasswordCredentials onAgent = (StandardUsernamePasswordCredentials)
                new ObjectInputStream(new ByteArrayInputStream(serialized)).readObject();
        assertThat(onAgent.getUsername(), is("x-access-token"));
        assertThat(onAgent.getPassword().getPlainText(), is(FakeEntire.token("repo_1")));
        assertThat(entire.mints.size(), is(1));
    }

    @Test
    void agentSnapshotsGetATokenWithAtLeastThirtyMinutesLeft(JenkinsRule r) throws Exception {
        entire.tokenLifetime = Duration.ofMinutes(20);
        EntireRepositoryCredentials live = new EntireRepositoryCredentials(entire.register(), "repo_1");

        live.getPassword();
        live.getPassword();
        assertThat(entire.mints.size(), is(1));

        CredentialsProvider.snapshot(StandardCredentials.class, live);
        assertThat(entire.mints.size(), is(2));
    }

    @Test
    void deserializedLiveCredentialsCannotMint(JenkinsRule r) throws Exception {
        EntireRepositoryCredentials live = new EntireRepositoryCredentials(entire.register(), "repo_1");

        EntireRepositoryCredentials copy = (EntireRepositoryCredentials)
                new ObjectInputStream(new ByteArrayInputStream(serialize(live))).readObject();

        assertThrows(IllegalStateException.class, copy::getPassword);
        assertThat(entire.mints, is(List.of()));
    }

    private void assertNoPrivateKey(byte[] bytes) {
        String pem = entire.keyPair.getPrivateKey().getPlainText();
        String body = pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
        String text = new String(bytes, StandardCharsets.ISO_8859_1);
        assertThat(text, not(containsString(body)));
        assertThat(
                text, not(containsString(new String(Base64.getDecoder().decode(body), StandardCharsets.ISO_8859_1))));
        assertThat(text, not(containsString("EntirePluginCredentials")));
        assertThat(text, not(containsString("Ed25519KeyPair")));
    }

    private static byte[] serialize(Object object) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(object);
        }
        return bytes.toByteArray();
    }
}
