package io.jenkins.plugins.entire.scm;

import hudson.Extension;
import io.jenkins.plugins.entire.webhook.EntireEvent;
import io.jenkins.plugins.entire.webhook.EntireEventListener;
import io.jenkins.plugins.entire.webhook.RefEvent;
import io.jenkins.plugins.entire.webhook.TrailChangeEvent;
import java.util.Optional;
import jenkins.scm.api.SCMEvent;

/** Turns verified Entire webhook deliveries into SCM events for {@link EntireSCMSource}s and navigators. */
@Extension
public class EntireWebhookTrigger extends EntireEventListener {
    @Override
    public void onEvent(EntireEvent event) {
        if (event instanceof RefEvent ref) {
            type(ref.type())
                    .ifPresent(type -> EntireSCMEvents.fireRef(
                            type, ref.repository().id(), ref.ref(), ref.isDeletion() ? null : ref.after()));
        } else if (event instanceof TrailChangeEvent trailChange) {
            TrailChangeEvent.Change change = trailChange.change();
            type(trailChange.type())
                    .ifPresent(type -> EntireSCMEvents.fireTrailChange(
                            type,
                            trailChange.repository().id(),
                            change.number(),
                            change.branch(),
                            change.base(),
                            change.headSha()));
        }
    }

    static Optional<SCMEvent.Type> type(String eventType) {
        switch (eventType) {
            case "ref.created", "trail.change.opened", "trail.change.reopened":
                return Optional.of(SCMEvent.Type.CREATED);
            case "ref.updated", "trail.change.updated":
                return Optional.of(SCMEvent.Type.UPDATED);
            case "ref.deleted", "trail.change.closed", "trail.change.merged":
                return Optional.of(SCMEvent.Type.REMOVED);
            default:
                return Optional.empty();
        }
    }
}
