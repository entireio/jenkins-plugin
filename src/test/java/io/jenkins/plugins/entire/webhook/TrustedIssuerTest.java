package io.jenkins.plugins.entire.webhook;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TrustedIssuerTest {
    @AfterEach
    void clearProperty() {
        System.clearProperty(EntireWebhookAction.TRUSTED_DOMAIN_PROPERTY);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://us-east-2.entire-ci-webhooks.entire.io",
                "https://eu-central-1.entire-ci-webhooks.entire.io",
                "https://new-region-9.entire-ci-webhooks.entire.io"
            })
    void trustsOneLabelUnderTheDefaultDomain(String issuer) {
        assertThat(EntireWebhookAction.isTrustedIssuer(issuer), is(true));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://entire-ci-webhooks.entire.io",
                "https://a.b.entire-ci-webhooks.entire.io",
                "https://evil-entire-ci-webhooks.entire.io",
                "https://us-east-2.entire-ci-webhooks.entire.io.evil.com",
                "http://us-east-2.entire-ci-webhooks.entire.io",
                "https://us-east-2.entire-ci-webhooks.entire.io/",
                "https://us-east-2.entire-ci-webhooks.entire.io/keys",
                "https://us-east-2.entire-ci-webhooks.entire.io:8443",
                "https://user@us-east-2.entire-ci-webhooks.entire.io",
                "https://us-east-2.entire-ci-webhooks.entire.io?x=1",
                "https://US-EAST-2.entire-ci-webhooks.entire.io",
                "https://-us.entire-ci-webhooks.entire.io",
                "not a url",
                ""
            })
    void rejectsAnythingElse(String issuer) {
        assertThat(EntireWebhookAction.isTrustedIssuer(issuer), is(false));
    }

    @Test
    void theTrustedDomainIsConfigurable() {
        System.setProperty(EntireWebhookAction.TRUSTED_DOMAIN_PROPERTY, " .Webhooks.Staging.Example. ");

        assertThat(EntireWebhookAction.isTrustedIssuer("https://eu.webhooks.staging.example"), is(true));
        assertThat(EntireWebhookAction.isTrustedIssuer("https://us-east-2.entire-ci-webhooks.entire.io"), is(false));
    }
}
