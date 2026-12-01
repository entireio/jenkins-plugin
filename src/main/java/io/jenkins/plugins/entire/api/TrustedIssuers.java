package io.jenkins.plugins.entire.api;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;
import jenkins.util.SystemProperties;

public final class TrustedIssuers {
    private static final Pattern LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");

    private TrustedIssuers() {}

    /**
     * Whether {@code issuer} is exactly {@code https://<one DNS label>.<domain>}, where the domain is the system
     * property {@code property} or else {@code defaultDomain}.
     */
    public static boolean trusts(String property, String defaultDomain, String issuer) {
        String domain = SystemProperties.getString(property, defaultDomain)
                .trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("^\\.+|\\.+$", "");
        return !domain.isEmpty() && isIssuerUnder(domain, issuer);
    }

    static boolean isIssuerUnder(String domain, String issuer) {
        URI uri;
        try {
            uri = new URI(issuer);
        } catch (URISyntaxException e) {
            return false;
        }
        String host = uri.getHost();
        if (host == null || !issuer.equals("https://" + host)) {
            return false;
        }
        String suffix = "." + domain;
        return host.endsWith(suffix)
                && LABEL.matcher(host.substring(0, host.length() - suffix.length()))
                        .matches();
    }
}
