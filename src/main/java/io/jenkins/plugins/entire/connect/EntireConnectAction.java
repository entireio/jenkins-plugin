package io.jenkins.plugins.entire.connect;

import com.cloudbees.plugins.credentials.Credentials;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.CredentialsStore;
import com.cloudbees.plugins.credentials.CredentialsStoreAction;
import com.cloudbees.plugins.credentials.common.IdCredentials;
import com.cloudbees.plugins.credentials.domains.Domain;
import hudson.Extension;
import hudson.ProxyConfiguration;
import hudson.Util;
import hudson.model.Cause;
import hudson.model.Failure;
import hudson.model.Item;
import hudson.model.ItemGroup;
import hudson.model.ModelObject;
import hudson.model.RootAction;
import hudson.model.TopLevelItem;
import hudson.model.TopLevelItemDescriptor;
import hudson.security.AccessControlled;
import io.jenkins.plugins.entire.ConnectLink;
import io.jenkins.plugins.entire.Ed25519KeyPair;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import io.jenkins.plugins.entire.api.IssuerKeys;
import io.jenkins.plugins.entire.api.Jws;
import io.jenkins.plugins.entire.api.Repository;
import io.jenkins.plugins.entire.api.TrustedIssuers;
import io.jenkins.plugins.entire.scm.EntireSCMNavigator;
import io.jenkins.plugins.entire.scm.EntireSCMSource;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.io.Serializable;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import jenkins.branch.BranchSource;
import jenkins.branch.MultiBranchProject;
import jenkins.branch.OrganizationFolder;
import jenkins.model.Jenkins;
import jenkins.model.JenkinsLocationConfiguration;
import jenkins.model.ModifiableTopLevelItemGroup;
import jenkins.util.SystemProperties;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.HttpResponses;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.StaplerResponse2;
import org.kohsuke.stapler.interceptor.RequirePOST;

/**
 * Connects Jenkins to Entire from the Jenkins plugin template: Jenkins registers a connect token signed by a new
 * key with Entire and sends the administrator there, and Entire returns an install receipt that names the new
 * instance plugin and its installation. Jenkins then creates the Entire plugin key credential, or replaces the
 * connection of an existing one.
 */
@Extension
public class EntireConnectAction implements RootAction {
    public static final String URL_NAME = "entire-connect";
    static final String WEB_APP_PROPERTY = EntireConnectAction.class.getName() + ".webAppUrl";
    static final String TEMPLATE_PROPERTY = EntireConnectAction.class.getName() + ".template";
    static final String TRUSTED_CORE_DOMAIN_PROPERTY = EntireConnectAction.class.getName() + ".trustedCoreDomain";
    static final String DEFAULT_WEB_APP = "https://entire.com";
    static final String DEFAULT_TEMPLATE = "jenkins";
    static final String DEFAULT_TRUSTED_CORE_DOMAIN = "auth.entire.io";
    static final String DEFAULT_CREDENTIAL_ID = "entire";
    private static final String MULTIBRANCH_PIPELINE =
            "org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject";
    private static final Pattern NOT_ID = Pattern.compile("[^a-z0-9_.]+");
    private static final int MAX_ID_NAME = 48;
    private static final Map<String, String> FORGES = Map.of("github", "GitHub", "gitlab", "GitLab");
    private static final Logger LOGGER = Logger.getLogger(EntireConnectAction.class.getName());

    // A connect link lasts 10 minutes and its receipt 5 more.
    private static final Duration PENDING_LIFETIME = Duration.ofMinutes(20);
    private static final int MAX_PENDING = 20;
    private static final int MAX_PENDING_KEYS = 1000;
    private static final String PENDING_ATTRIBUTE = EntireConnectAction.class.getName() + ".pending";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Clock clock = Clock.systemUTC();
    // Not in the session, which a servlet container may write to disk.
    private final Map<String, PendingKey> pendingKeys = new ConcurrentHashMap<>();
    volatile Predicate<String> trustedCore = EntireConnectAction::isTrustedCore;
    volatile ReceiptVerifier.Keys keys = new IssuerKeys(ProxyConfiguration::newHttpClient, clock)::key;

    /**
     * @param credentialId the credential whose connection this replaces, or {@code null} when it creates one, named
     *     after the project chosen in Entire
     */
    record Pending(String context, String credentialId, String connectUrl, Instant connectBefore, Instant expiresAt)
            implements Serializable {
        boolean isFor(String context, String credentialId) {
            return this.context.equals(context) && Objects.equals(this.credentialId, credentialId);
        }

        Pending withoutConnectUrl() {
            return new Pending(context, credentialId, null, connectBefore, expiresAt);
        }
    }

    private record PendingKey(Ed25519KeyPair keyPair, Instant expiresAt) {}

    private record Started(Pending pending, Ed25519KeyPair keyPair) {}

    /** Jenkins itself, or a folder, and the credentials store there that Connect adds credentials to. */
    record Place(String context, ModelObject contextObject, CredentialsStore store) {
        String location() {
            return contextObject instanceof Item item ? item.getFullDisplayName() : "Jenkins";
        }

        AccessControlled acl() {
            return (AccessControlled) contextObject;
        }
    }

    record Found(CredentialsStore store, Domain domain, IdCredentials credentials) {}

    @Override
    public String getIconFileName() {
        return null;
    }

    @Override
    public String getDisplayName() {
        return "Connect to Entire";
    }

    @Override
    public String getUrlName() {
        return URL_NAME;
    }

    /**
     * @param store the store, or the credentials dialog's wrapper of it
     * @return the page that connects the credential again, relative to the Jenkins root, or {@code null} when
     *     the store is not one this page can update
     */
    public static String pagePath(Object store, EntirePluginCredentials credentials) {
        String context = storeContextName(store);
        return credentials == null || context == null ? null : path("", context, credentials.getId());
    }

    /**
     * @param store the store, or the credentials dialog's wrapper of it
     * @return the page that connects a new credential in that store's folder, relative to the Jenkins root, or
     *     {@code null} when Connect cannot add credentials there
     */
    public static String newConnectionPath(Object store) {
        String context = storeContextName(store);
        return context == null ? null : path("", context, null);
    }

    static String path(String action, String context, String credentialId) {
        return URL_NAME + "/" + action + "?context=" + encode(context)
                + (credentialId == null ? "" : "&credential=" + encode(credentialId));
    }

    @SuppressWarnings("lgtm[jenkins/csrf]")
    public void doIndex(
            StaplerRequest2 req,
            StaplerResponse2 rsp,
            @QueryParameter String context,
            @QueryParameter String credential)
            throws IOException, ServletException {
        req.getView(page(req, context, credential), "index.jelly").forward(req, rsp);
    }

    /** Sends the browser on to Entire once the connection is prepared. */
    @SuppressWarnings("lgtm[jenkins/csrf]")
    public void doContinue(
            StaplerRequest2 req,
            StaplerResponse2 rsp,
            @QueryParameter String context,
            @QueryParameter String credential)
            throws IOException, ServletException {
        ConnectPage page = page(req, context, credential);
        if (page.getConnectUrl() == null) {
            rsp.sendRedirect2(req.getContextPath() + "/" + page.getPagePath());
            return;
        }
        req.getView(page, "continue.jelly").forward(req, rsp);
    }

    private ConnectPage page(StaplerRequest2 req, String context, String credential) {
        Place place = place(context);
        String id = Util.fixEmptyAndTrim(credential);
        EntirePluginCredentials existing = id == null ? null : entireCredentials(place, id);
        if (existing != null) {
            place.acl().checkPermission(CredentialsProvider.UPDATE);
        } else {
            place.acl().checkPermission(CredentialsProvider.CREATE);
            id = null;
        }
        List<EntirePluginCredentials> others = new ArrayList<>();
        if (existing == null && place.acl().hasPermission(CredentialsProvider.VIEW)) {
            for (Found found : all(place)) {
                if (found.credentials() instanceof EntirePluginCredentials c) {
                    others.add(c);
                }
            }
        }
        return new ConnectPage(place, existing, prepared(req, place.context(), id), others, template());
    }

    @RequirePOST
    public HttpResponse doStart(
            StaplerRequest2 req,
            @QueryParameter String context,
            @QueryParameter String credential,
            @QueryParameter boolean webhooks)
            throws InterruptedException {
        Place place = place(context);
        String id = Util.fixEmptyAndTrim(credential);
        if (id != null) {
            place.acl().checkPermission(CredentialsProvider.UPDATE);
            requireEntireCredentials(place, id);
        } else {
            place.acl().checkPermission(CredentialsProvider.CREATE);
        }
        ConnectPage.BaseUrl base = ConnectPage.BaseUrl.configured();
        if (base.getProblem() != null) {
            throw new Failure(base.getProblem());
        }
        Map<String, Pending> pending = pending(req);
        prune(pending);
        if (pending.size() >= MAX_PENDING) {
            throw new Failure("Too many connections are in progress in this session. Finish one, or wait "
                    + PENDING_LIFETIME.toMinutes() + " minutes.");
        }
        if (pendingKeys.size() >= MAX_PENDING_KEYS) {
            throw new Failure(
                    "Too many connections are in progress. Wait " + PENDING_LIFETIME.toMinutes() + " minutes.");
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String state = Jws.base64Url(bytes);
        Instant now = clock.instant();
        Ed25519KeyPair keyPair = Ed25519KeyPair.generate();
        String link = ConnectLink.sign(keyPair, template(), base.getUrl(), webhooks && base.isHttps(), state, now);
        URI connect;
        try {
            connect = ConnectHandles.create(webApp(), template(), link);
        } catch (ConnectHandles.RejectedException e) {
            throw new Failure("Entire did not start the connection. " + e.getMessage());
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Could not start a connection with Entire at " + webApp(), e);
            throw new Failure("Could not start the connection with Entire at " + webApp() + ". See the Jenkins log.");
        }
        pendingKeys.put(state, new PendingKey(keyPair, now.plus(PENDING_LIFETIME)));
        pending.put(
                state,
                new Pending(
                        place.context(),
                        id,
                        connect.toString(),
                        ConnectLink.expiresAt(now),
                        now.plus(PENDING_LIFETIME)));
        return HttpResponses.redirectViaContextPath(
                "/" + path(base.isRedirect() ? "continue" : "", place.context(), id));
    }

    // Entire redirects the browser here, so this takes GET; the state kept in this session stops forged requests.
    @SuppressWarnings("lgtm[jenkins/csrf]")
    public HttpResponse doCallback(
            StaplerRequest2 req,
            @QueryParameter String state,
            @QueryParameter String receipt,
            @QueryParameter String error)
            throws IOException, InterruptedException {
        Started started = state == null ? null : take(req, state);
        if (started == null) {
            throw new Failure("This connection did not start in this browser session, or it started more than "
                    + PENDING_LIFETIME.toMinutes() + " minutes ago. Start again.");
        }
        if (error != null) {
            throw new Failure(
                    "access_denied".equals(error)
                            ? "The connection was cancelled in Entire."
                            : "Entire could not connect this Jenkins"
                                    + (error.matches("[A-Za-z0-9_.-]{1,64}") ? ": " + error : "") + ".");
        }
        ReceiptVerifier.Receipt verified = verify(receipt);
        if (!verified.state().equals(state)) {
            throw new Failure("The connection code belongs to a different connection.");
        }
        return complete(req, started, verified);
    }

    @RequirePOST
    public HttpResponse doPaste(StaplerRequest2 req, @QueryParameter String context, @QueryParameter String receipt)
            throws IOException, InterruptedException {
        Place place = place(context);
        place.acl().checkAnyPermission(CredentialsProvider.CREATE, CredentialsProvider.UPDATE);
        ReceiptVerifier.Receipt verified = verify(receipt);
        Started started = take(req, verified.state());
        if (started == null) {
            throw new Failure("The connection code did not start in this browser session, or it is more than "
                    + PENDING_LIFETIME.toMinutes() + " minutes old. Start again.");
        }
        if (!started.pending().context().equals(place.context())) {
            throw new Failure("The connection code belongs to a connection started elsewhere in Jenkins.");
        }
        return complete(req, started, verified);
    }

    /** Shows a new connection, and what to do with it next. */
    @SuppressWarnings({"lgtm[jenkins/csrf]", "lgtm[jenkins/no-permission-check]"})
    public void doConnected(
            StaplerRequest2 req,
            StaplerResponse2 rsp,
            @QueryParameter String context,
            @QueryParameter String credential,
            @QueryParameter boolean created)
            throws IOException, ServletException {
        Place place = place(context);
        place.acl().checkAnyPermission(CredentialsProvider.CREATE, CredentialsProvider.UPDATE);
        EntirePluginCredentials credentials = requireEntireCredentials(place, Util.fixEmptyAndTrim(credential));
        req.getView(new ConnectedPage(place, credentials, created), "index.jelly")
                .forward(req, rsp);
    }

    /** Creates an Organization Folder of the credential's installation, beside the credential. */
    @RequirePOST
    public HttpResponse doCreateFolder(@QueryParameter String context, @QueryParameter String credential)
            throws IOException {
        Place place = place(context);
        if (!(place.contextObject() instanceof ModifiableTopLevelItemGroup group)) {
            throw new Failure("Jobs cannot be created in " + place.location() + ".");
        }
        place.acl().checkPermission(Item.CREATE);
        EntirePluginCredentials credentials = requireEntireCredentials(place, Util.fixEmptyAndTrim(credential));
        String folderName = freeName(credentials.getId(), name -> ((ItemGroup<?>) group).getItem(name) != null);
        Jenkins.checkGoodName(folderName);
        TopLevelItem item = group.createProject(
                Jenkins.get().getDescriptorByType(OrganizationFolder.DescriptorImpl.class), folderName, true);
        OrganizationFolder folder = (OrganizationFolder) item;
        folder.getNavigators().replace(new EntireSCMNavigator(credentials.getId()));
        folder.save();
        folder.scheduleBuild(0, new Cause.UserIdCause());
        return HttpResponses.redirectViaContextPath("/" + folder.getUrl());
    }

    /** Creates a Multibranch Pipeline of one of the credential's repositories, beside the credential. */
    @RequirePOST
    public HttpResponse doCreatePipeline(
            @QueryParameter String context, @QueryParameter String credential, @QueryParameter String repository)
            throws IOException, InterruptedException {
        Place place = place(context);
        if (!(place.contextObject() instanceof ModifiableTopLevelItemGroup group)) {
            throw new Failure("Jobs cannot be created in " + place.location() + ".");
        }
        place.acl().checkPermission(Item.CREATE);
        TopLevelItemDescriptor descriptor = multibranchPipeline();
        if (descriptor == null) {
            throw new Failure("Multibranch Pipelines need the Pipeline: Multibranch plugin.");
        }
        EntirePluginCredentials credentials = requireEntireCredentials(place, Util.fixEmptyAndTrim(credential));
        String repositoryId = Util.fixEmptyAndTrim(repository);
        if (repositoryId == null) {
            throw new Failure("Choose a repository.");
        }
        Repository chosen = credentials
                .client()
                .repository(repositoryId)
                .orElseThrow(() -> new Failure("Entire gives Jenkins no repository " + repositoryId + "."));
        String base = chosen.fullName() == null
                ? chosen.id()
                : chosen.fullName().substring(chosen.fullName().lastIndexOf('/') + 1);
        String jobName = freeName(base, name -> ((ItemGroup<?>) group).getItem(name) != null);
        Jenkins.checkGoodName(jobName);
        MultiBranchProject<?, ?> project = (MultiBranchProject<?, ?>) group.createProject(descriptor, jobName, true);
        project.getSourcesList().add(new BranchSource(new EntireSCMSource(credentials.getId(), chosen.id())));
        project.save();
        project.scheduleBuild(0, new Cause.UserIdCause());
        return HttpResponses.redirectViaContextPath("/" + project.getUrl());
    }

    /** @return the Multibranch Pipeline job type, or {@code null} when Pipeline: Multibranch is not installed */
    static TopLevelItemDescriptor multibranchPipeline() {
        return Jenkins.get().getDescriptor(MULTIBRANCH_PIPELINE) instanceof TopLevelItemDescriptor d ? d : null;
    }

    /** Sets the Jenkins URL to the one this browser uses. */
    @RequirePOST
    public HttpResponse doUseJenkinsUrl(@QueryParameter String context, @QueryParameter String credential)
            throws IOException {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        JenkinsLocationConfiguration location = JenkinsLocationConfiguration.get();
        location.setUrl(Jenkins.get().getRootUrlFromRequest());
        location.save();
        return HttpResponses.redirectViaContextPath(
                "/" + path("", context == null ? "" : context, Util.fixEmptyAndTrim(credential)));
    }

    private ReceiptVerifier.Receipt verify(String receipt) throws InterruptedException {
        try {
            return ReceiptVerifier.verify(receipt, trustedCore, keys, template(), clock.instant());
        } catch (ReceiptVerifier.InvalidReceiptException e) {
            throw new Failure("The connection code from Entire was rejected: " + e.getMessage() + ".");
        }
    }

    private HttpResponse complete(StaplerRequest2 req, Started started, ReceiptVerifier.Receipt receipt)
            throws IOException {
        Pending pending = started.pending();
        Place place = place(pending.context());
        Ed25519KeyPair keyPair = started.keyPair();
        String id;
        if (pending.credentialId() != null) {
            id = pending.credentialId();
            place.acl().checkPermission(CredentialsProvider.UPDATE);
            Found found = find(place, id);
            if (found == null || !(found.credentials() instanceof EntirePluginCredentials current)) {
                throw new Failure("The credential " + id + " was removed while connecting. Start again.");
            }
            EntirePluginCredentials connected = current.connectedTo(
                    keyPair, receipt.coreUrl(), receipt.pluginSlug(), receipt.installationId(), receipt.manageUrl());
            if (!found.store().updateCredentials(found.domain(), current, connected)) {
                throw new Failure("The credential changed while connecting. Start again.");
            }
        } else {
            place.acl().checkPermission(CredentialsProvider.CREATE);
            id = credentialId(place, receipt.projectName());
            EntirePluginCredentials created = new EntirePluginCredentials(
                            CredentialsScope.GLOBAL,
                            id,
                            description(receipt),
                            keyPair.getPrivateKey(),
                            keyPair.getPublicKey())
                    .connectedTo(
                            keyPair,
                            receipt.coreUrl(),
                            receipt.pluginSlug(),
                            receipt.installationId(),
                            receipt.manageUrl());
            if (!place.store().addCredentials(Domain.global(), created)) {
                throw new Failure("Could not add the credential " + id + ". Start again.");
            }
        }
        pending(req)
                .replaceAll(
                        (state, p) -> p.isFor(pending.context(), pending.credentialId()) ? p.withoutConnectUrl() : p);
        return HttpResponses.redirectViaContextPath("/" + path("connected", pending.context(), id)
                + (pending.credentialId() == null ? "&created=true" : ""));
    }

    static Place place(String context) {
        String contextName = context == null ? "" : context;
        ModelObject contextObject;
        if (contextName.isEmpty()) {
            contextObject = Jenkins.get();
        } else if (Jenkins.get().getItemByFullName(contextName) instanceof ItemGroup<?> group
                && group instanceof Item item) {
            contextObject = item;
        } else {
            throw new Failure("There is no folder " + contextName + ".");
        }
        CredentialsStore writable = null;
        for (CredentialsStore store : CredentialsProvider.lookupStores(contextObject)) {
            if (store.getContext() == contextObject && (writable == null || store.isDomainsModifiable())) {
                writable = store;
            }
        }
        if (writable == null) {
            throw new Failure("Credentials cannot be stored in " + contextName + ".");
        }
        return new Place(contextName, contextObject, writable);
    }

    static List<Found> all(Place place) {
        List<Found> all = new ArrayList<>();
        for (CredentialsStore store : CredentialsProvider.lookupStores(place.contextObject())) {
            if (store.getContext() != place.contextObject()) {
                continue;
            }
            for (Domain domain : store.getDomains()) {
                for (Credentials c : store.getCredentials(domain)) {
                    if (c instanceof IdCredentials id) {
                        all.add(new Found(store, domain, id));
                    }
                }
            }
        }
        return all;
    }

    static Found find(Place place, String id) {
        for (Found found : all(place)) {
            if (found.credentials().getId().equals(id)) {
                return found;
            }
        }
        return null;
    }

    private static EntirePluginCredentials entireCredentials(Place place, String id) {
        Found found = find(place, id);
        return found != null && found.credentials() instanceof EntirePluginCredentials c ? c : null;
    }

    private static EntirePluginCredentials requireEntireCredentials(Place place, String id) {
        EntirePluginCredentials credentials = id == null ? null : entireCredentials(place, id);
        if (credentials == null) {
            throw new Failure("There is no Entire plugin key credential " + id + " in " + place.location() + ".");
        }
        return credentials;
    }

    /** @return an unused ID naming the project, such as {@code entire-acme} */
    static String credentialId(Place place, String projectName) {
        String name = projectName == null
                ? ""
                : NOT_ID.matcher(Normalizer.normalize(projectName.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                                .replaceAll("\\p{M}", ""))
                        .replaceAll("-");
        if (name.length() > MAX_ID_NAME) {
            name = name.substring(0, MAX_ID_NAME);
        }
        name = name.replaceAll("^-+|-+$", "");
        String base = name.isEmpty() ? DEFAULT_CREDENTIAL_ID : DEFAULT_CREDENTIAL_ID + "-" + name;
        return freeName(base, id -> find(place, id) != null);
    }

    static String description(ReceiptVerifier.Receipt receipt) {
        if (receipt.projectName() == null) {
            return "Entire";
        }
        String forge = receipt.forge() == null || receipt.forge().equals("entire")
                ? null
                : FORGES.getOrDefault(receipt.forge(), receipt.forge());
        return "Entire: " + receipt.projectName() + (forge == null ? "" : " (" + forge + ")");
    }

    private static String freeName(String base, Predicate<String> taken) {
        String name = base;
        for (int n = 2; taken.test(name); n++) {
            name = base + "-" + n;
        }
        return name;
    }

    static String template() {
        return SystemProperties.getString(TEMPLATE_PROPERTY, DEFAULT_TEMPLATE);
    }

    static String webApp() {
        return SystemProperties.getString(WEB_APP_PROPERTY, DEFAULT_WEB_APP).replaceAll("/+$", "");
    }

    static boolean isTrustedCore(String issuer) {
        return TrustedIssuers.trusts(TRUSTED_CORE_DOMAIN_PROPERTY, DEFAULT_TRUSTED_CORE_DOMAIN, issuer);
    }

    static String contextName(ModelObject context) {
        if (context instanceof Jenkins) {
            return "";
        }
        if (context instanceof ItemGroup<?> && context instanceof Item item) {
            return item.getFullName();
        }
        return null;
    }

    private static String storeContextName(Object store) {
        CredentialsStore s;
        if (store instanceof CredentialsStore direct) {
            s = direct;
        } else if (store instanceof CredentialsStoreAction.DomainWrapper domain) {
            s = domain.getStore();
        } else if (store instanceof CredentialsStoreAction.CredentialsWrapper credentials) {
            s = credentials.getStore();
        } else {
            return null;
        }
        return contextName(s.getContext());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Pending> pending(StaplerRequest2 req) {
        HttpSession session = req.getSession(true);
        Object pending = session.getAttribute(PENDING_ATTRIBUTE);
        if (pending instanceof ConcurrentHashMap<?, ?> map) {
            return (Map<String, Pending>) map;
        }
        Map<String, Pending> created = new ConcurrentHashMap<>();
        session.setAttribute(PENDING_ATTRIBUTE, created);
        return created;
    }

    private String prepared(StaplerRequest2 req, String context, String credentialId) {
        Instant now = clock.instant();
        return pending(req).values().stream()
                .filter(p ->
                        p.isFor(context, credentialId) && p.connectUrl() != null && now.isBefore(p.connectBefore()))
                .max(Comparator.comparing(Pending::connectBefore))
                .map(Pending::connectUrl)
                .orElse(null);
    }

    private Started take(StaplerRequest2 req, String state) {
        Map<String, Pending> pending = pending(req);
        prune(pending);
        Pending started = pending.remove(state);
        if (started == null) {
            return null;
        }
        PendingKey key = pendingKeys.remove(state);
        return key == null ? null : new Started(started, key.keyPair());
    }

    private void prune(Map<String, Pending> pending) {
        Instant now = clock.instant();
        pending.values().removeIf(p -> !now.isBefore(p.expiresAt()));
        pendingKeys.values().removeIf(k -> !now.isBefore(k.expiresAt()));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
