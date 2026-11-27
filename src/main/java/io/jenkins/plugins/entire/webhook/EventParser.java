package io.jenkins.plugins.entire.webhook;

import io.jenkins.plugins.entire.webhook.EntireEvent.Account;
import io.jenkins.plugins.entire.webhook.EntireEvent.Commit;
import io.jenkins.plugins.entire.webhook.EntireEvent.Delivery;
import io.jenkins.plugins.entire.webhook.EntireEvent.Person;
import io.jenkins.plugins.entire.webhook.EntireEvent.Repository;
import io.jenkins.plugins.entire.webhook.EntireEvent.Trail;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.sf.json.JSONArray;
import net.sf.json.JSONObject;

final class EventParser {
    static final class MalformedException extends Exception {
        private static final long serialVersionUID = 1L;

        MalformedException(String message) {
            super(message);
        }
    }

    private static final Set<String> REF_TYPES = Set.of("ref.created", "ref.updated", "ref.deleted");
    private static final Set<String> TRAIL_CHANGE_TYPES = Set.of(
            "trail.change.opened",
            "trail.change.updated",
            "trail.change.closed",
            "trail.change.reopened",
            "trail.change.merged");
    private static final String TRAIL_CHANGE_GATES_TYPE = "trail.change.gates.updated";
    private static final List<String> FIELD_NAMES = List.of("state", "title", "branch", "base", "head_sha");

    private EventParser() {}

    static Delivery delivery(JSONObject body) throws MalformedException {
        JSONObject event = requiredObject(body, "event");
        return new Delivery(
                required(body, "delivery_id"),
                required(body, "plugin_id"),
                required(body, "installation_id"),
                string(body, "core_url"),
                string(body, "api_url"),
                required(event, "id"),
                required(event, "type"),
                instant(event, "time"));
    }

    /** Empty for an event type this plugin does not handle. */
    static Optional<EntireEvent> parse(Delivery delivery, JSONObject body) throws MalformedException {
        String type = delivery.eventType();
        if (!REF_TYPES.contains(type) && !TRAIL_CHANGE_TYPES.contains(type) && !TRAIL_CHANGE_GATES_TYPE.equals(type)) {
            return Optional.empty();
        }
        JSONObject payload = requiredObject(requiredObject(body, "event"), "payload");
        Repository repository = repository(requiredObject(payload, "repository"));
        Trail trail = trail(object(payload, "trail"));
        if (REF_TYPES.contains(type)) {
            return Optional.of(new RefEvent(
                    delivery,
                    repository,
                    required(payload, "ref"),
                    required(payload, "before"),
                    required(payload, "after"),
                    payload.optBoolean("forced"),
                    account(object(payload, "pusher")),
                    commit(object(payload, "commit"))));
        }
        JSONObject change = requiredObject(payload, "change");
        if (TRAIL_CHANGE_TYPES.contains(type)) {
            return Optional.of(new TrailChangeEvent(
                    delivery,
                    repository,
                    trail,
                    new TrailChangeEvent.Change(
                            required(change, "id"),
                            change.optLong("number"),
                            string(change, "title"),
                            string(change, "state"),
                            string(change, "branch"),
                            string(change, "base"),
                            string(change, "head_sha"),
                            account(object(change, "author")),
                            instant(change, "created_at"),
                            instant(change, "updated_at"),
                            instant(change, "merged_at")),
                    changedFields(object(payload, "changed_fields")),
                    account(object(payload, "actor")),
                    commit(object(payload, "commit"))));
        }
        List<TrailChangeGatesEvent.Gate> gates = new ArrayList<>();
        JSONArray gateArray = payload.optJSONArray("gates");
        if (gateArray != null) {
            for (Object element : gateArray) {
                if (element instanceof JSONObject gate && !gate.isNullObject()) {
                    gates.add(gate(gate));
                }
            }
        }
        return Optional.of(new TrailChangeGatesEvent(
                delivery,
                repository,
                trail,
                required(change, "id"),
                change.optLong("number"),
                string(payload, "head_sha"),
                payload.optLong("version"),
                gate(requiredObject(payload, "gate")),
                gates));
    }

    private static Repository repository(JSONObject repository) throws MalformedException {
        return new Repository(
                required(repository, "id"),
                string(repository, "path"),
                string(repository, "default_branch"),
                string(repository, "clone_url"),
                string(repository, "entire_clone_url"));
    }

    private static Trail trail(JSONObject trail) {
        String id = trail == null ? null : string(trail, "id");
        return id == null ? null : new Trail(id, trail.optLong("number"));
    }

    private static Account account(JSONObject holder) {
        JSONObject account = holder == null ? null : object(holder, "account");
        String id = account == null ? null : string(account, "id");
        return id == null ? null : new Account(id, string(account, "handle"));
    }

    private static Commit commit(JSONObject commit) {
        if (commit == null) {
            return null;
        }
        return new Commit(
                string(commit, "subject"), person(object(commit, "author")), person(object(commit, "committer")));
    }

    private static Person person(JSONObject person) {
        return person == null ? null : new Person(string(person, "name"), string(person, "email"));
    }

    private static Map<String, TrailChangeEvent.FieldChange> changedFields(JSONObject fields) {
        Map<String, TrailChangeEvent.FieldChange> changes = new LinkedHashMap<>();
        if (fields == null) {
            return changes;
        }
        for (String name : FIELD_NAMES) {
            JSONObject change = object(fields, name);
            if (change != null) {
                changes.put(name, new TrailChangeEvent.FieldChange(string(change, "from"), string(change, "to")));
            }
        }
        return changes;
    }

    private static TrailChangeGatesEvent.Gate gate(JSONObject gate) {
        return new TrailChangeGatesEvent.Gate(
                string(gate, "type"),
                string(gate, "key"),
                string(gate, "status"),
                string(gate, "previous_status"),
                gate.optBoolean("blocking"));
    }

    private static String required(JSONObject object, String key) throws MalformedException {
        String value = string(object, key);
        if (value == null || value.isEmpty()) {
            throw new MalformedException("missing " + key);
        }
        return value;
    }

    private static JSONObject requiredObject(JSONObject object, String key) throws MalformedException {
        JSONObject value = object(object, key);
        if (value == null) {
            throw new MalformedException("missing " + key);
        }
        return value;
    }

    private static JSONObject object(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof JSONObject json && !json.isNullObject() ? json : null;
    }

    private static String string(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String s ? s : null;
    }

    private static Instant instant(JSONObject object, String key) {
        String value = string(object, key);
        if (value == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
