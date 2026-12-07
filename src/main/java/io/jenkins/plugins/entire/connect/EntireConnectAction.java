package io.jenkins.plugins.entire.connect;

import com.cloudbees.plugins.credentials.Credentials;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsStore;
import com.cloudbees.plugins.credentials.domains.Domain;
import hudson.Extension;
import hudson.ProxyConfiguration;
import hudson.model.Failure;
import hudson.model.Item;
import hudson.model.ItemGroup;
import hudson.model.ModelObject;
import hudson.model.RootAction;
import hudson.security.AccessControlled;
import io.jenkins.plugins.entire.ConnectLink;
import io.jenkins.plugins.entire.Ed25519KeyPair;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import io.jenkins.plugins.entire.api.IssuerKeys;
import io.jenkins.plugins.entire.api.Jws;
import io.jenkins.plugins.entire.api.TrustedIssuers;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.io.Serializable;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import jenkins.util.SystemProperties;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.HttpResponses;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.StaplerResponse2;
import org.kohsuke.stapler.interceptor.RequirePOST;

/**
 * Connects an Entire plugin key credential to Entire from the Jenkins plugin template: Jenkins sends the
 * administrator to Entire with a link signed by a new key, and Entire returns an install receipt that names the
 * new instance plugin and its installation. The credential then takes the new key.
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

    record Pending(String context, String credentialId, String connectUrl, Instant connectBefore, Instant expiresAt)
            implements Serializable {
        boolean isFor(String context, String credentialId) {
            return this.context.equals(context) && this.credentialId.equals(credentialId);
        }

        Pending withoutConnectUrl() {
            return new Pending(context, credentialId, null, connectBefore, expiresAt);
        }
    }

    private record PendingKey(Ed25519KeyPair keyPair, Instant expiresAt) {}

    private record Started(Pending pending, Ed25519KeyPair keyPair) {}

    record Target(
            String context,
            ModelObject contextObject,
            CredentialsStore store,
            Domain domain,
            EntirePluginCredentials credentials) {}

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
     * @param store the store the credential's update dialog renders for
     * @return the connect page of the credential, relative to the Jenkins root, or {@code null} when the store
     *     is not one this page can update
     */
    public static String pagePath(Object store, EntirePluginCredentials credentials) {
        if (credentials == null || !(store instanceof CredentialsStore s)) {
            return null;
        }
        String context = contextName(s.getContext());
        return context == null ? null : pagePath(context, credentials.getId());
    }

    public void doIndex(
            StaplerRequest2 req,
            StaplerResponse2 rsp,
            @QueryParameter String context,
            @QueryParameter String credential)
            throws IOException, ServletException {
        Target target = target(context, credential);
        req.getView(new ConnectPage(target, template(), prepared(req, target)), "index.jelly")
                .forward(req, rsp);
    }

    @RequirePOST
    public HttpResponse doStart(
            StaplerRequest2 req,
            @QueryParameter String context,
            @QueryParameter String credential,
            @QueryParameter boolean webhooks)
            throws InterruptedException {
        Target target = target(context, credential);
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
                        target.context(),
                        target.credentials().getId(),
                        connect.toString(),
                        ConnectLink.expiresAt(now),
                        now.plus(PENDING_LIFETIME)));
        return HttpResponses.redirectViaContextPath(
                "/" + pagePath(target.context(), target.credentials().getId()));
    }

    public HttpResponse doCallback(
            StaplerRequest2 req,
            @QueryParameter String state,
            @QueryParameter String receipt,
            @QueryParameter String error)
            throws IOException, InterruptedException {
        Started started = state == null ? null : take(req, state);
        if (started == null) {
            throw new Failure("This connection did not start in this browser session, or it started more than "
                    + PENDING_LIFETIME.toMinutes() + " minutes ago. Start again from the credential.");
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
    public HttpResponse doPaste(
            StaplerRequest2 req,
            @QueryParameter String context,
            @QueryParameter String credential,
            @QueryParameter String receipt)
            throws IOException, InterruptedException {
        Target target = target(context, credential);
        ReceiptVerifier.Receipt verified = verify(receipt);
        Started started = take(req, verified.state());
        if (started == null) {
            throw new Failure("The connection code did not start in this browser session, or it is more than "
                    + PENDING_LIFETIME.toMinutes() + " minutes old. Start again.");
        }
        if (!started.pending().context().equals(target.context())
                || !started.pending().credentialId().equals(target.credentials().getId())) {
            throw new Failure("The connection code belongs to a different credential.");
        }
        return complete(req, started, verified);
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
        Target target = target(pending.context(), pending.credentialId());
        EntirePluginCredentials current = target.credentials();
        EntirePluginCredentials connected = current.connectedTo(
                started.keyPair(), receipt.coreUrl(), receipt.pluginSlug(), receipt.installationId());
        if (!target.store().updateCredentials(target.domain(), current, connected)) {
            throw new Failure("The credential changed while connecting. Start again.");
        }
        pending(req)
                .replaceAll(
                        (state, p) -> p.isFor(pending.context(), pending.credentialId()) ? p.withoutConnectUrl() : p);
        return HttpResponses.redirectViaContextPath("/" + pagePath(pending.context(), pending.credentialId()));
    }

    static Target target(String context, String credentialId) {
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
        ((AccessControlled) contextObject).checkPermission(CredentialsProvider.UPDATE);
        if (credentialId != null) {
            for (CredentialsStore store : CredentialsProvider.lookupStores(contextObject)) {
                if (store.getContext() != contextObject) {
                    continue;
                }
                for (Domain domain : store.getDomains()) {
                    for (Credentials c : store.getCredentials(domain)) {
                        if (c instanceof EntirePluginCredentials credentials
                                && credentials.getId().equals(credentialId)) {
                            return new Target(contextName, contextObject, store, domain, credentials);
                        }
                    }
                }
            }
        }
        throw new Failure("There is no Entire plugin key credential " + credentialId + " in "
                + (contextName.isEmpty() ? "Jenkins" : contextName) + ".");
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

    private static String contextName(ModelObject context) {
        if (context instanceof Jenkins) {
            return "";
        }
        if (context instanceof ItemGroup<?> && context instanceof Item item) {
            return item.getFullName();
        }
        return null;
    }

    private static String pagePath(String context, String credentialId) {
        return URL_NAME + "/?context=" + encode(context) + "&credential=" + encode(credentialId);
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

    private String prepared(StaplerRequest2 req, Target target) {
        Instant now = clock.instant();
        return pending(req).values().stream()
                .filter(p -> p.isFor(target.context(), target.credentials().getId())
                        && p.connectUrl() != null
                        && now.isBefore(p.connectBefore()))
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
