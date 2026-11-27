package io.jenkins.plugins.entire.api;

import net.sf.json.JSONNull;
import net.sf.json.JSONObject;

final class Json {
    private Json() {}

    static String string(JSONObject object, String key) {
        Object value = object.opt(key);
        return value == null || value instanceof JSONNull ? null : value.toString();
    }
}
