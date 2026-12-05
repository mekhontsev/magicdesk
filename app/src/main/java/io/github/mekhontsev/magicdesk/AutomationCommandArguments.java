package io.github.mekhontsev.magicdesk;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Checks the structural vocabulary published by the catalog; operations own runtime semantics. */
final class AutomationCommandArguments {
    private AutomationCommandArguments() { }

    static JSONObject parseObject(String text) throws JSONException {
        final JSONTokener tokens = new JSONTokener(text);
        final Object value = tokens.nextValue();
        if (!(value instanceof JSONObject object) || tokens.nextClean() != 0) {
            throw new JSONException("Expected one JSON object");
        }
        return object;
    }

    static void check(JSONObject schema, JSONObject arguments) throws JSONException {
        checkObject(schema, arguments == null ? new JSONObject() : arguments);
    }

    private static void checkObject(JSONObject schema, JSONObject args) throws JSONException {
        checkFields(schema, args);
        if (args.length() < schema.optInt("minProperties", 0)
                || args.length() > schema.optInt("maxProperties", Integer.MAX_VALUE))
            throw new IllegalArgumentException("Invalid number of fields");
        final JSONObject properties = schema.optJSONObject("properties");
        final Object extra = schema.opt("additionalProperties");
        if (properties == null && (extra == null || Boolean.TRUE.equals(extra))) return;
        for (var keys = args.keys(); keys.hasNext();) {
            final String key = keys.next();
            JSONObject rule = properties == null ? null : properties.optJSONObject(key);
            if (rule == null) {
                if (Boolean.FALSE.equals(extra)) throw new IllegalArgumentException("Unknown argument: " + key);
                if (!(extra instanceof JSONObject additionalRule)) continue;
                rule = additionalRule;
            }
            try {
                checkValue(rule, args.get(key));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(key + ": " + e.getMessage(), e);
            }
        }
    }

    private static void checkValue(JSONObject rule, Object value) throws JSONException {
        if (rule.length() == 0) return; // An explicitly unconstrained payload belongs to its consumer.
        final String type = rule.getString("type");
        if (!matches(type, value)) throw new IllegalArgumentException("Expected " + type);
        final JSONArray choices = rule.optJSONArray("enum");
        if (choices != null) {
            boolean found = false;
            for (int i = 0; i < choices.length(); i++) {
                if (choices.get(i).equals(value)) { found = true; break; }
            }
            if (!found) throw new IllegalArgumentException("Expected one of " + choices);
        }
        if (value instanceof JSONObject object) {
            checkObject(rule, object);
        } else if (value instanceof JSONArray array) {
            if (array.length() < rule.optInt("minItems", 0)
                    || array.length() > rule.optInt("maxItems", Integer.MAX_VALUE))
                throw new IllegalArgumentException("Invalid number of items");
            final JSONObject items = rule.getJSONObject("items");
            for (int i = 0; i < array.length(); ++i) {
                try { checkValue(items, array.get(i)); }
                catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("[" + i + "]: " + e.getMessage(), e);
                }
            }
        } else if (value instanceof Number n &&
                (n.doubleValue() < rule.optDouble("minimum", Double.NEGATIVE_INFINITY)
                || n.doubleValue() > rule.optDouble("maximum", Double.POSITIVE_INFINITY))) {
            throw new IllegalArgumentException("Number outside allowed range");
        }
    }

    private static void checkFields(JSONObject schema, JSONObject args) throws JSONException {
        final JSONArray required = schema.optJSONArray("required");
        if (required != null) {
            for (int i = 0; i < required.length(); i++) {
                final String key = required.getString(i);
                if (!args.has(key)) throw new IllegalArgumentException("Missing argument: " + key);
            }
        }
        JSONObject not = schema.optJSONObject("not");
        if (not != null && containsFields(not, args))
            throw new IllegalArgumentException("Cannot combine " + not.getJSONArray("required"));
        JSONObject when = schema.optJSONObject("if");
        if (when != null && containsFields(when, args)) checkFields(schema.getJSONObject("then"), args);
        JSONArray all = schema.optJSONArray("allOf");
        if (all != null) for (int i = 0; i < all.length(); i++) checkFields(all.getJSONObject(i), args);
        checkAlternatives(schema.optJSONArray("oneOf"), args, true);
        checkAlternatives(schema.optJSONArray("anyOf"), args, false);
    }

    // Catalog selectors are required-key sets, not alternative payload types.
    private static boolean containsFields(JSONObject selector, JSONObject args) throws JSONException {
        JSONArray keys = selector.getJSONArray("required");
        for (int i = 0; i < keys.length(); i++) if (!args.has(keys.getString(i))) return false;
        return true;
    }

    private static void checkAlternatives(JSONArray alternatives, JSONObject args, boolean exclusive) throws JSONException {
        if (alternatives == null) return;
        int count = 0;
        for (int i = 0; i < alternatives.length(); i++) {
            if (containsFields(alternatives.getJSONObject(i), args)) {
                if (!exclusive) return;
                ++count;
            }
        }
        if (count != 1) throw new IllegalArgumentException(
                (exclusive ? "Expected exactly one of " : "Expected at least one of ") + alternatives);
    }

    static boolean matches(String type, Object value) {
        return switch (type) {
            case "string" -> value instanceof String;
            case "boolean" -> value instanceof Boolean;
            case "integer" -> JsonNumbers.isInteger(value);
            case "number" -> value instanceof Number number && Double.isFinite(number.doubleValue());
            case "object" -> value instanceof JSONObject;
            case "array" -> value instanceof JSONArray;
            default -> false;
        };
    }
}
