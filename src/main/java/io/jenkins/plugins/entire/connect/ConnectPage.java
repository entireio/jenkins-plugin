package io.jenkins.plugins.entire.connect;

import io.jenkins.plugins.entire.EntirePluginCredentials;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;
import jenkins.model.JenkinsLocationConfiguration;

public final class ConnectPage {
    private static final Pattern IPV4_LOOPBACK = Pattern.compile("127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}");

    private final EntireConnectAction.Place place;
    private final EntirePluginCredentials credentials;
    private final String credentialId;
    private final boolean credentialIdInUse;
    private final String connectUrl;
    private final List<EntirePluginCredentials> otherCredentials;
    private final String template;
    private final BaseUrl baseUrl;

    ConnectPage(
            EntireConnectAction.Place place,
            EntirePluginCredentials credentials,
            String credentialId,
            boolean credentialIdInUse,
            String connectUrl,
            List<EntirePluginCredentials> otherCredentials,
            String template) {
        this.place = place;
        this.credentials = credentials;
        this.credentialId = credentialId;
        this.credentialIdInUse = credentialIdInUse;
        this.connectUrl = connectUrl;
        this.otherCredentials = otherCredentials;
        this.template = template;
        this.baseUrl = BaseUrl.configured();
    }

    /** @return the credential whose connection this page replaces, or {@code null} when it creates one */
    public EntirePluginCredentials getCredentials() {
        return credentials;
    }

    public String getCredentialId() {
        return credentialId;
    }

    public boolean isCredentialIdInUse() {
        return credentialIdInUse;
    }

    /** @return the Entire plugin key credentials already in this folder, when creating one */
    public List<EntirePluginCredentials> getOtherCredentials() {
        return otherCredentials;
    }

    public String getContext() {
        return place.context();
    }

    public String getLocation() {
        return place.location();
    }

    public String getTemplate() {
        return template;
    }

    public BaseUrl getBaseUrl() {
        return baseUrl;
    }

    /** @return where to send the browser for the connection prepared most recently, or {@code null} */
    public String getConnectUrl() {
        return connectUrl;
    }

    /** @return this page, relative to the Jenkins root */
    public String getPagePath() {
        return EntireConnectAction.path("", place.context(), credentials == null ? null : credentials.getId());
    }

    public String reconnectPath(EntirePluginCredentials other) {
        return EntireConnectAction.path("", place.context(), other.getId());
    }

    public boolean isCanSetJenkinsUrl() {
        return Jenkins.get().hasPermission(Jenkins.ADMINISTER);
    }

    /** @return the Jenkins URL this browser uses */
    public String getBrowserUrl() {
        return Jenkins.get().getRootUrlFromRequest().replaceAll("/+$", "");
    }

    /** @return whether this browser uses Jenkins at another origin than its Jenkins URL, so its session would be lost */
    public boolean isBrowsingElsewhere() {
        return baseUrl.getUrl() != null && !origin(baseUrl.getUrl()).equals(origin(getBrowserUrl()));
    }

    private static String origin(String url) {
        URI uri = URI.create(url);
        int port = uri.getPort() != -1 ? uri.getPort() : "https".equals(uri.getScheme()) ? 443 : 80;
        return uri.getScheme() + "://"
                + (uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT)) + ":" + port;
    }

    /**
     * Jenkins's configured root URL, which Entire derives the instance's webhook and post-install URLs from.
     * {@link #isRedirect()} is whether Entire may send the browser back to Jenkins: on https, or on http to a
     * loopback host. Otherwise Entire shows the receipt for the administrator to paste.
     */
    public static final class BaseUrl {
        private final String url;
        private final String problem;
        private final boolean https;
        private final boolean loopback;
        private final boolean unset;

        private BaseUrl(String url, String problem, boolean https, boolean loopback, boolean unset) {
            this.url = url;
            this.problem = problem;
            this.https = https;
            this.loopback = loopback;
            this.unset = unset;
        }

        public String getUrl() {
            return url;
        }

        public String getProblem() {
            return problem;
        }

        public boolean isHttps() {
            return https;
        }

        public boolean isRedirect() {
            return https || loopback;
        }

        /** @return whether only this computer can open the Jenkins URL */
        public boolean isLoopback() {
            return loopback;
        }

        public boolean isUnset() {
            return unset;
        }

        static BaseUrl configured() {
            String configured = JenkinsLocationConfiguration.get().getUrl();
            if (configured == null || configured.isBlank()) {
                return new BaseUrl(
                        null,
                        "Jenkins needs its own URL first. Set it under Manage Jenkins » System.",
                        false,
                        false,
                        true);
            }
            URI uri;
            try {
                uri = new URI(configured.strip());
            } catch (URISyntaxException e) {
                return problem("The Jenkins URL " + configured + " is not a valid URL.");
            }
            String scheme = uri.getScheme();
            if (!("https".equals(scheme) || "http".equals(scheme))
                    || uri.getHost() == null
                    || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                return problem("The Jenkins URL " + configured
                        + " must be an http or https URL with a host and no credentials, query or fragment.");
            }
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            for (String segment : path.split("/", -1)) {
                if (segment.equals(".") || segment.equals("..")) {
                    return problem("The Jenkins URL " + configured + " must not contain . or .. path segments.");
                }
            }
            String url = uri.toString().replaceAll("/+$", "");
            boolean https = "https".equals(scheme);
            return new BaseUrl(url, null, https, isLoopback(uri.getHost()), false);
        }

        private static BaseUrl problem(String problem) {
            return new BaseUrl(null, problem, false, false, false);
        }

        private static boolean isLoopback(String host) {
            String h = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
            return h.equals("localhost")
                    || (h.endsWith(".localhost") && h.length() > ".localhost".length())
                    || h.equals("::1")
                    || h.equals("0:0:0:0:0:0:0:1")
                    || IPV4_LOOPBACK.matcher(h).matches();
        }
    }
}
