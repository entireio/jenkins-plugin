package io.jenkins.plugins.entire.webhook;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;

import com.cloudbees.hudson.plugins.folder.Folder;
import com.cloudbees.plugins.credentials.domains.Domain;
import io.jenkins.plugins.entire.webhook.ConfiguredInstallations.Installation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.jvnet.hudson.test.junit.jupiter.JenkinsSessionExtension;

class ConfiguredInstallationsRestartTest {
    @RegisterExtension
    private final JenkinsSessionExtension sessions = new JenkinsSessionExtension();

    @Test
    void findsTheInstallationsOfEveryStoreAfterARestart() throws Throwable {
        sessions.then(r -> {
            ConfiguredInstallationsTest.store(r.jenkins)
                    .addCredentials(
                            Domain.global(),
                            ConfiguredInstallationsTest.credentials("root", "jenkins-acme", "ins_ROOT"));
            Folder folder = r.jenkins.createProject(Folder.class, "team");
            ConfiguredInstallationsTest.store(folder)
                    .addCredentials(
                            Domain.global(),
                            ConfiguredInstallationsTest.credentials("team", "jenkins-acme", "ins_TEAM"));
        });
        sessions.then(r -> assertThat(
                ConfiguredInstallations.get().find(found -> true),
                containsInAnyOrder(
                        new Installation("jenkins-acme", "ins_ROOT"), new Installation("jenkins-acme", "ins_TEAM"))));
    }
}
