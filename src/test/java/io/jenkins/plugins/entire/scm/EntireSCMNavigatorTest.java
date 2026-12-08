package io.jenkins.plugins.entire.scm;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import java.io.File;
import java.nio.file.Path;
import jenkins.branch.MultiBranchProject;
import jenkins.branch.OrganizationFolder;
import jenkins.scm.api.SCMSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class EntireSCMNavigatorTest {
    @TempDir
    Path tmp;

    private FakeEntire entire;

    @BeforeEach
    void start() throws Exception {
        entire = new FakeEntire();
        SampleRepository api = new SampleRepository(new File(tmp.toFile(), "api"));
        api.write("main", "Jenkinsfile", "echo 'hello'");
        SampleRepository docs = new SampleRepository(new File(tmp.toFile(), "docs"));
        docs.write("main", "README.md", "no pipeline here");
        entire.add("repo_1", "acme/api", api);
        entire.add("repo_2", "acme/docs", docs);
    }

    @AfterEach
    void stop() {
        entire.close();
    }

    @Test
    void organizationFolderCreatesAProjectPerRepositoryWithAJenkinsfile(JenkinsRule r) throws Exception {
        r.jenkins.setQuietPeriod(0);
        entire.register();
        OrganizationFolder folder = r.jenkins.createProject(OrganizationFolder.class, "acme");
        folder.getNavigators().add(new EntireSCMNavigator(FakeEntire.CREDENTIALS_ID));

        folder.scheduleBuild2(0).getFuture().get();
        r.waitUntilNoActivity();

        assertThat(folder.getItemByProjectName("acme/docs"), nullValue());
        MultiBranchProject<?, ?> api = folder.getItemByProjectName("acme/api");
        assertThat(api, notNullValue());
        assertThat(api.getSCMSources().size(), is(1));
        SCMSource source = api.getSCMSources().get(0);
        assertThat(source, instanceOf(EntireSCMSource.class));
        assertThat(((EntireSCMSource) source).getRepositoryId(), is("repo_1"));
        assertThat(source.getId(), is("entire::entire::repo_1"));
        assertThat(api.getItems().stream().map(i -> i.getName()).toList(), contains("main"));
    }
}
