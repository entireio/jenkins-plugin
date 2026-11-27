package io.jenkins.plugins.entire.webhook;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.anEmptyMap;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.jenkins.plugins.entire.webhook.EntireEvent.Account;
import io.jenkins.plugins.entire.webhook.EntireEvent.Trail;
import io.jenkins.plugins.entire.webhook.TrailChangeEvent.FieldChange;
import io.jenkins.plugins.entire.webhook.TrailChangeGatesEvent.Gate;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.sf.json.JSONObject;
import org.junit.jupiter.api.Test;

class EventParserTest {
    private static final String REPOSITORY = """
            {"id": "repo_01M3", "path": "/et/acme/api",
             "clone_url": "https://aws-us-east-2.entire.io/et/acme/api.git",
             "entire_clone_url": "entire://aws-us-east-2.entire.io/et/acme/api"}
            """;

    @Test
    void parsesATrailChangeUpdate() throws Exception {
        TrailChangeEvent event = (TrailChangeEvent) parse(
                "trail.change.updated", """
                {
                  "repository": %s,
                  "trail": {"id": "trl_01T", "number": 7},
                  "change": {
                    "id": "chg_01C", "number": 42, "title": "Add webhooks", "state": "open",
                    "branch": "feature/webhooks", "base": "main", "head_sha": "%s",
                    "author": {"account": {"id": "user_01AUTHOR"}},
                    "created_at": "2026-11-26T10:00:00Z", "updated_at": "2026-11-27T00:00:00+01:00"
                  },
                  "changed_fields": {
                    "head_sha": {"from": "%s", "to": "%s"},
                    "state": {"from": "draft", "to": "open"},
                    "branch": {"from": null, "to": "feature/webhooks"}
                  },
                  "actor": null,
                  "commit": {"subject": "Add webhooks", "author": {"name": "A", "email": "a@example.com"}}
                }
                """.formatted(REPOSITORY, "b".repeat(40), "a".repeat(40), "b".repeat(40)));

        assertThat(event.repository().id(), is("repo_01M3"));
        assertThat(event.repository().defaultBranch(), nullValue());
        assertThat(event.trail(), is(new Trail("trl_01T", 7)));
        assertThat(
                event.change(),
                is(new TrailChangeEvent.Change(
                        "chg_01C",
                        42,
                        "Add webhooks",
                        "open",
                        "feature/webhooks",
                        "main",
                        "b".repeat(40),
                        new Account("user_01AUTHOR", null),
                        Instant.parse("2026-11-26T10:00:00Z"),
                        Instant.parse("2026-11-26T23:00:00Z"),
                        null)));
        assertThat(
                event.changedFields(),
                is(Map.of(
                        "head_sha", new FieldChange("a".repeat(40), "b".repeat(40)),
                        "state", new FieldChange("draft", "open"),
                        "branch", new FieldChange(null, "feature/webhooks"))));
        assertThat(event.actor(), nullValue());
        assertThat(event.commit().subject(), is("Add webhooks"));
    }

    @Test
    void parsesAnOpenedChangeWithoutTrailOrHead() throws Exception {
        TrailChangeEvent event = (TrailChangeEvent) parse("trail.change.opened", """
                {
                  "repository": %s,
                  "trail": null,
                  "change": {"id": "chg_01C", "number": 1, "title": "Draft", "state": "draft",
                             "branch": "wip", "base": "main", "head_sha": null, "author": null,
                             "created_at": "2026-11-27T00:00:00Z", "updated_at": "2026-11-27T00:00:00Z"},
                  "actor": {"account": {"id": "svc_01BOT"}},
                  "commit": null
                }
                """.formatted(REPOSITORY));

        assertThat(event.trail(), nullValue());
        assertThat(event.change().headSha(), nullValue());
        assertThat(event.change().author(), nullValue());
        assertThat(event.changedFields(), anEmptyMap());
        assertThat(event.actor(), is(new Account("svc_01BOT", null)));
        assertThat(event.commit(), nullValue());
    }

    @Test
    void parsesAGatesUpdate() throws Exception {
        TrailChangeGatesEvent event =
                (TrailChangeGatesEvent) parse("trail.change.gates.updated", """
                {
                  "repository": %s,
                  "trail": {"id": "trl_01T", "number": 7},
                  "change": {"id": "chg_01C", "number": 42},
                  "head_sha": "%s",
                  "version": 3,
                  "gate": {"type": "plugin", "key": "jenkins-acme", "status": "failed",
                           "previous_status": "pending", "blocking": true},
                  "gates": [
                    {"type": "plugin", "key": "jenkins-acme", "status": "failed", "blocking": true},
                    {"type": "checks", "key": "checks", "status": "passed", "blocking": false}
                  ]
                }
                """.formatted(REPOSITORY, "b".repeat(40)));

        assertThat(event.changeId(), is("chg_01C"));
        assertThat(event.changeNumber(), is(42L));
        assertThat(event.headSha(), is("b".repeat(40)));
        assertThat(event.version(), is(3L));
        assertThat(event.gate(), is(new Gate("plugin", "jenkins-acme", "failed", "pending", true)));
        assertThat(
                event.gates(),
                is(List.of(
                        new Gate("plugin", "jenkins-acme", "failed", null, true),
                        new Gate("checks", "checks", "passed", null, false))));
    }

    @Test
    void recognisesRefCreationAndDeletionOfTags() throws Exception {
        String zero = "0".repeat(40);
        RefEvent created = (RefEvent) parse("ref.created", ref("refs/tags/v1", zero, "a".repeat(40)));
        RefEvent deleted = (RefEvent) parse("ref.deleted", ref("refs/heads/old", "a".repeat(64), "0".repeat(64)));

        assertThat(created.isCreation(), is(true));
        assertThat(created.isTag(), is(true));
        assertThat(created.tagName(), is("v1"));
        assertThat(created.branchName(), nullValue());
        assertThat(created.pusher(), nullValue());
        assertThat(created.commit(), nullValue());
        assertThat(deleted.isDeletion(), is(true));
        assertThat(deleted.branchName(), is("old"));
    }

    @Test
    void ignoresUnhandledTypesButRejectsHandledOnesMissingFields() throws Exception {
        assertThat(parseOptional("installation.created", "{}"), is(Optional.empty()));
        assertThrows(
                EventParser.MalformedException.class,
                () -> parse("trail.change.merged", "{\"repository\": " + REPOSITORY + "}"));
        assertThrows(EventParser.MalformedException.class, () -> EventParser.delivery(JSONObject.fromObject("{}")));
    }

    private static String ref(String ref, String before, String after) {
        return """
                {"repository": %s, "ref": "%s", "before": "%s", "after": "%s", "forced": false,
                 "pusher": null, "commit": null}
                """.formatted(REPOSITORY, ref, before, after);
    }

    private static EntireEvent parse(String type, String payload) throws Exception {
        return parseOptional(type, payload).orElseThrow();
    }

    private static Optional<EntireEvent> parseOptional(String type, String payload) throws Exception {
        JSONObject body = JSONObject.fromObject("""
                {"delivery_id": "dlv_1", "plugin_id": "jenkins-acme", "installation_id": "ins_01ABC",
                 "core_url": "https://us.auth.entire.io", "api_url": "https://aws-us-east-2.api.entire.io",
                 "event": {"id": "evt_1", "type": "%s", "time": "2026-11-27T00:00:00Z", "payload": %s}}
                """.formatted(type, payload));
        return EventParser.parse(EventParser.delivery(body), body);
    }
}
