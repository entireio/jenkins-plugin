package io.jenkins.plugins.entire.connect;

import hudson.model.Item;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;
import jenkins.model.JenkinsLocationConfiguration;

public final class ConnectPage {
    private static final Pattern IPV4_LOOPBACK = Pattern.compile("127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}");

    private final EntireConnectAction.Target target;
    private final String template;
    private final BaseUrl baseUrl;
    private final String connectUrl;

    ConnectPage(EntireConnectAction.Target target, String template, String connectUrl) {
        this.target = target;
        this.template = template;
        this.baseUrl = BaseUrl.configured();
        this.connectUrl = connectUrl;
    }

    public EntirePluginCredentials getCredentials() {
        return target.credentials();
    }

    public String getContext() {
        return target.context();
    }

    public String getLocation() {
        return target.contextObject() instanceof Item item ? item.getFullDisplayName() : "Jenkins";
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

    public boolean isConnected() {
        EntirePluginCredentials credentials = getCredentials();
        return credentials.getPluginSlug() != null
                && credentials.getInstallationId() != null
                && credentials.getCoreUrl() != null;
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
        private final boolean redirect;

        private BaseUrl(String url, String problem, boolean https, boolean redirect) {
            this.url = url;
            this.problem = problem;
            this.https = https;
            this.redirect = redirect;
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
            return redirect;
        }

        static BaseUrl configured() {
            String configured = JenkinsLocationConfiguration.get().getUrl();
            if (configured == null || configured.isBlank()) {
                return problem("Set the Jenkins URL under Manage Jenkins » System first.");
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
            return new BaseUrl(url, null, https, https || isLoopback(uri.getHost()));
        }

        private static BaseUrl problem(String problem) {
            return new BaseUrl(null, problem, false, false);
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
