package io.jenkins.plugins.entire.checks;

import hudson.Extension;
import hudson.model.Job;
import io.jenkins.plugins.checks.status.AbstractStatusChecksProperties;

@Extension
public class EntireStatusChecksProperties extends AbstractStatusChecksProperties {
    @Override
    public boolean isApplicable(Job<?, ?> job) {
        return EntireCheckTargetResolver.applies(job);
    }

    @Override
    public String getName(Job<?, ?> job) {
        return "Jenkins";
    }

    @Override
    public boolean isSkipped(Job<?, ?> job) {
        return false;
    }
}
