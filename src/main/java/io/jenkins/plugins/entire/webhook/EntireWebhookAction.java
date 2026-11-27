package io.jenkins.plugins.entire.webhook;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import hudson.Extension;
import hudson.ProxyConfiguration;
import hudson.model.Item;
import hudson.model.ItemGroup;
import hudson.model.UnprotectedRootAction;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import jenkins.model.Jenkins;
import jenkins.util.SystemProperties;
import net.sf.json.JSONException;
import net.sf.json.JSONObject;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.StaplerResponse2;

/**
 * Receives Entire webhook deliveries at {@code /entire-webhook/}. Register the URL with its trailing slash: without
 * it Jenkins answers with a redirect, which Entire does not follow.
 */
@Extension
public class EntireWebhookAction implements UnprotectedRootAction {
    public static final String URL_NAME = "entire-webhook";
    static final String TRUSTED_DOMAIN_PROPERTY = EntireWebhookAction.class.getName() + ".trustedDomain";
    static final String DEFAULT_TRUSTED_DOMAIN = "entire-ci-webhooks.entire.io";

    private static final Logger LOGGER = Logger.getLogger(EntireWebhookAction.class.getName());
    private static final int MAX_BODY_BYTES = 5 << 20;
    private static final Duration DELIVERY_RETENTION = Duration.ofHours(72);
    private static final int DELIVERY_CAPACITY = 10_000;

    private final Clock clock = Clock.systemUTC();
    private final DeliveryVerifier verifier =
            new DeliveryVerifier(new DeliveryKeys(ProxyConfiguration::newHttpClient, clock), clock);
    private final ExpiringSet handledDeliveries = new ExpiringSet(DELIVERY_CAPACITY, true, clock);
    volatile Predicate<String> trustedIssuer = EntireWebhookAction::isTrustedIssuer;

    private record Installation(String pluginSlug, String installationId) {}

    @Override
    public String getIconFileName() {
        return null;
    }

    @Override
    public String getDisplayName() {
        return null;
    }

    @Override
    public String getUrlName() {
        return URL_NAME;
    }

    public void doIndex(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException, InterruptedException {
        if (!"POST".equals(req.getMethod())) {
            rsp.setHeader("Allow", "POST");
            respond(rsp, 405, "Entire webhook deliveries must be POSTed");
            return;
        }
        byte[] body = readBody(req);
        if (body == null) {
            respond(rsp, 413, "The delivery exceeds " + MAX_BODY_BYTES + " bytes");
            return;
        }
        Set<Installation> installations;
        Set<String> audiences;
        try {
            DeliveryVerifier.Authenticated token = verifier.authenticate(req.getHeader("Authorization"), trustedIssuer);
            installations = configuredInstallations();
            Set<String> slugs =
                    installations.stream().map(Installation::pluginSlug).collect(Collectors.toUnmodifiableSet());
            audiences = verifier.verify(token, body, slugs::contains);
        } catch (DeliveryVerifier.RejectedException e) {
            LOGGER.log(e.level(), "Rejected an Entire webhook delivery with HTTP {0}: {1}", new Object[] {
                e.status(), e.getMessage()
            });
            if (e.status() == 503) {
                rsp.setHeader("Retry-After", "30");
            }
            respond(rsp, e.status(), e.status() == 503 ? "Try again later" : "Unauthorized");
            return;
        }

        EntireEvent.Delivery delivery;
        Optional<EntireEvent> event;
        try {
            JSONObject json = JSONObject.fromObject(new String(body, StandardCharsets.UTF_8));
            delivery = EventParser.delivery(json);
            if (!audiences.contains(delivery.pluginSlug())) {
                throw new EventParser.MalformedException("plugin_id is not the JWT audience");
            }
            event = EventParser.parse(delivery, json);
        } catch (JSONException | EventParser.MalformedException e) {
            LOGGER.log(Level.WARNING, "Rejected a malformed Entire webhook delivery: {0}", e.getMessage());
            respond(rsp, 400, "Malformed delivery");
            return;
        }

        if (!installations.contains(new Installation(delivery.pluginSlug(), delivery.installationId()))) {
            LOGGER.log(
                    Level.INFO,
                    "Ignoring Entire delivery {0} for installation {1} of {2}, which no credential configures",
                    new Object[] {delivery.deliveryId(), delivery.installationId(), delivery.pluginSlug()});
            respond(rsp, 200, "No credential for this installation");
            return;
        }
        if (event.isEmpty()) {
            LOGGER.log(Level.FINE, "Ignoring Entire delivery {0} of unhandled type {1}", new Object[] {
                delivery.deliveryId(), delivery.eventType()
            });
            respond(rsp, 200, "Event type not handled");
            return;
        }
        if (handledDeliveries.add(delivery.deliveryId(), clock.instant().plus(DELIVERY_RETENTION))
                == ExpiringSet.Result.PRESENT) {
            LOGGER.log(Level.FINE, "Ignoring repeated Entire delivery {0}", delivery.deliveryId());
            respond(rsp, 200, "Already received");
            return;
        }
        LOGGER.log(Level.FINE, "Accepted Entire delivery {0} of type {1}", new Object[] {
            delivery.deliveryId(), delivery.eventType()
        });
        EntireEventListener.fireAsync(event.get());
        respond(rsp, 200, "Accepted");
    }

    private static byte[] readBody(StaplerRequest2 req) throws IOException {
        if (req.getContentLengthLong() > MAX_BODY_BYTES) {
            return null;
        }
        try (InputStream in = req.getInputStream()) {
            byte[] body = in.readNBytes(MAX_BODY_BYTES + 1);
            return body.length > MAX_BODY_BYTES ? null : body;
        }
    }

    static boolean isTrustedIssuer(String issuer) {
        String domain = SystemProperties.getString(TRUSTED_DOMAIN_PROPERTY, DEFAULT_TRUSTED_DOMAIN)
                .trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("^\\.+|\\.+$", "");
        return !domain.isEmpty() && DeliveryVerifier.isIssuerUnder(domain, issuer);
    }

    private static Set<Installation> configuredInstallations() {
        Set<Installation> installations = new HashSet<>();
        try (ACLContext ignored = ACL.as2(ACL.SYSTEM2)) {
            Jenkins jenkins = Jenkins.get();
            addInstallations(jenkins, installations);
            for (Item item : jenkins.allItems(Item.class)) {
                if (item instanceof ItemGroup<?> group) {
                    addInstallations(group, installations);
                }
            }
        }
        return installations;
    }

    private static void addInstallations(ItemGroup<?> group, Set<Installation> installations) {
        for (EntirePluginCredentials credentials :
                CredentialsProvider.lookupCredentialsInItemGroup(EntirePluginCredentials.class, group, ACL.SYSTEM2)) {
            if (credentials.getPluginSlug() != null && credentials.getInstallationId() != null) {
                installations.add(new Installation(credentials.getPluginSlug(), credentials.getInstallationId()));
            }
        }
    }

    private static void respond(StaplerResponse2 rsp, int status, String message) throws IOException {
        rsp.setStatus(status);
        rsp.setContentType("text/plain;charset=UTF-8");
        try (PrintWriter writer = rsp.getWriter()) {
            writer.println(message);
        }
    }
}
