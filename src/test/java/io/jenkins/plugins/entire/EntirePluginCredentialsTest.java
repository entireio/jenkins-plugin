package io.jenkins.plugins.entire;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import java.nio.file.Files;
import java.util.List;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.htmlunit.HttpMethod;
import org.htmlunit.WebRequest;
import org.htmlunit.html.HtmlPage;
import org.htmlunit.util.NameValuePair;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class EntirePluginCredentialsTest {
    private static final String DOMAIN = "credentials/store/system/domain/_/";
    private static final String MANAGE = "https://entire.com/gh/acme/-/settings/plugins/jenkins-acme/installed";

    @Test
    void storesPrivateKeyEncrypted(JenkinsRule r) throws Exception {
        Ed25519KeyPair pair = Ed25519KeyPair.generate();
        SystemCredentialsProvider provider = SystemCredentialsProvider.getInstance();
        provider.getCredentials().add(credentials(pair));
        provider.save();

        String xml = Files.readString(r.jenkins.getRootDir().toPath().resolve("credentials.xml"));
        assertThat(xml, not(containsString("PRIVATE KEY")));
        assertThat(xml, containsString(pair.getPublicKey()));

        SystemCredentialsProvider reloaded = (SystemCredentialsProvider) Jenkins.XSTREAM2.fromXML(xml);
        EntirePluginCredentials loaded =
                (EntirePluginCredentials) reloaded.getCredentials().get(0);
        assertThat(loaded.getPublicKey(), is(pair.getPublicKey()));
        assertThat(
                loaded.getPrivateKey().getPlainText(), is(pair.getPrivateKey().getPlainText()));
    }

    @Test
    void createDialogShowsTheGeneratedPublicKey(JenkinsRule r) throws Exception {
        try (JenkinsRule.WebClient wc = r.createWebClient()) {
            HtmlPage dialog = dialog(wc, DOMAIN + "dialog2?kind=" + EntirePluginCredentials.class.getName());
            String shown = dialog.querySelector(".entire-public-key").getTextContent();
            assertThat(shown, containsString("-----BEGIN PUBLIC KEY-----"));
            assertThat(hidden(dialog, "_.publicKey"), is(shown));
            assertThat(hidden(dialog, "_.privateKey"), not(containsString("PRIVATE KEY")));

            JSONObject credentials = submitted(dialog, "entire", "");
            post(wc, DOMAIN + "createCredentials", new JSONObject().element("credentials", credentials));

            List<EntirePluginCredentials> saved = stored();
            assertThat(saved, hasSize(1));
            assertThat(saved.get(0).getId(), is("entire"));
            assertThat(saved.get(0).getPublicKey(), is(shown));
            assertThat(saved.get(0).getPluginSlug(), is("jenkins-acme"));
            assertThat(saved.get(0).getInstallationId(), is("ins_01ABC"));
            assertThat(saved.get(0).getCoreUrl(), is("https://us.auth.entire.io"));
        }
    }

    @Test
    void updateDialogKeepsTheKeyPair(JenkinsRule r) throws Exception {
        Ed25519KeyPair pair = Ed25519KeyPair.generate();
        EntirePluginCredentials existing = credentials(pair);
        existing.setManageUrl(MANAGE);
        SystemCredentialsProvider.getInstance().getCredentials().add(existing);

        try (JenkinsRule.WebClient wc = r.createWebClient()) {
            HtmlPage dialog = dialog(wc, DOMAIN + "credential/entire/updateDialog");
            assertThat(dialog.querySelector(".entire-public-key").getTextContent(), is(pair.getPublicKey()));

            post(wc, DOMAIN + "credential/entire/updateSubmit", submitted(dialog, "entire", "updated"));
        }

        EntirePluginCredentials saved = stored().get(0);
        assertThat(saved.getDescription(), is("updated"));
        assertThat(saved.getPublicKey(), is(pair.getPublicKey()));
        assertThat(saved.getPrivateKey().getPlainText(), is(pair.getPrivateKey().getPlainText()));
        assertThat(saved.getManageUrl(), is(MANAGE));
    }

    @Test
    void keepsOnlyAWebPageAsTheManageUrl(JenkinsRule r) {
        EntirePluginCredentials credentials = credentials(Ed25519KeyPair.generate());

        credentials.setManageUrl("javascript:alert(1)");
        assertThat(credentials.getManageUrl(), nullValue());

        credentials.setManageUrl(MANAGE);
        assertThat(credentials.getManageUrl(), is(MANAGE));
    }

    @Test
    void clientNeedsTheInstallationDetails(JenkinsRule r) {
        EntirePluginCredentials credentials = credentials(Ed25519KeyPair.generate());
        credentials.setPluginSlug("jenkins-acme");
        credentials.setCoreUrl("https://us.auth.entire.io");

        IllegalStateException e = assertThrows(IllegalStateException.class, credentials::client);
        assertThat(e.getMessage(), containsString("installation ID"));

        credentials.setInstallationId("ins_01ABC");
        assertThat(credentials.client(), notNullValue());
    }

    // The dialogs are fragments whose scripts expect the surrounding credentials page, so they are rendered
    // without JavaScript and submitted as the JSON form data the browser would build from them.
    private static HtmlPage dialog(JenkinsRule.WebClient wc, String path) throws Exception {
        wc.getOptions().setJavaScriptEnabled(false);
        return wc.goTo(path);
    }

    private static String hidden(HtmlPage dialog, String name) {
        return dialog.getElementsByName(name).get(0).getAttribute("value");
    }

    private static JSONObject submitted(HtmlPage dialog, String id, String description) {
        return new JSONObject()
                .element("stapler-class", EntirePluginCredentials.class.getName())
                .element("scope", CredentialsScope.SYSTEM.name())
                .element("id", id)
                .element("description", description)
                .element("privateKey", hidden(dialog, "_.privateKey"))
                .element("publicKey", hidden(dialog, "_.publicKey"))
                .element("manageUrl", hidden(dialog, "_.manageUrl"))
                .element("pluginSlug", "jenkins-acme")
                .element("installationId", "ins_01ABC")
                .element("coreUrl", "https://us.auth.entire.io/");
    }

    private static void post(JenkinsRule.WebClient wc, String path, JSONObject json) throws Exception {
        WebRequest request = new WebRequest(wc.createCrumbedUrl(path), HttpMethod.POST);
        request.setRequestParameters(List.of(new NameValuePair("json", json.toString())));
        wc.getPage(request);
    }

    private static EntirePluginCredentials credentials(Ed25519KeyPair pair) {
        return new EntirePluginCredentials(
                CredentialsScope.SYSTEM, "entire", null, pair.getPrivateKey(), pair.getPublicKey());
    }

    private static List<EntirePluginCredentials> stored() {
        return SystemCredentialsProvider.getInstance().getCredentials().stream()
                .filter(EntirePluginCredentials.class::isInstance)
                .map(EntirePluginCredentials.class::cast)
                .toList();
    }
}
