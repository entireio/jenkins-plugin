package io.jenkins.plugins.entire.webhook;

import hudson.Extension;
import hudson.security.csrf.CrumbExclusion;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

@Extension
public class EntireWebhookCrumbExclusion extends CrumbExclusion {
    private static final String PATH = "/" + EntireWebhookAction.URL_NAME + "/";

    @Override
    public boolean process(HttpServletRequest req, HttpServletResponse resp, FilterChain chain)
            throws IOException, ServletException {
        if (PATH.equals(req.getPathInfo())) {
            chain.doFilter(req, resp);
            return true;
        }
        return false;
    }
}
