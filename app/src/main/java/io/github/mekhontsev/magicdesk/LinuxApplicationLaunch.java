package io.github.mekhontsev.magicdesk;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Bounded argv and explicit environment; never rewrites application policy or command flags. */
final class LinuxApplicationLaunch {
    static JSONObject prepare(JSONObject args) throws JSONException {
        JSONArray supplied = args.getJSONArray("argv");
        if (supplied.length() < 1 || supplied.length() > 128) throw new IllegalArgumentException("argv must contain 1..128 strings");
        JSONArray argv = new JSONArray(), env = new JSONArray();
        long total = 0;
        for (int i = 0; i < supplied.length(); ++i) {
            Object item = supplied.get(i);
            if (!(item instanceof String s) || s.indexOf('\0') >= 0 || (total += s.length()) > 65536)
                throw new IllegalArgumentException("Invalid Linux launch arguments");
            if (i == 0 && (s.isEmpty() || s.startsWith("-")))
                throw new IllegalArgumentException("Missing executable or application id");
            argv.put(s);
        }
        if (args.has("environment")) {
            JSONObject environment = args.getJSONObject("environment");
            if (environment.length() > 32) throw new IllegalArgumentException("Too many environment overrides");
            for (var keys = environment.keys(); keys.hasNext();) {
                String key = keys.next();
                Object value = environment.get(key);
                if (!ShellCommandLine.isVariableName(key) || !(value instanceof String text)
                        || text.indexOf('\0') >= 0 || (total += (long) key.length() + text.length()) > 65536)
                    throw new IllegalArgumentException("Invalid environment override");
                env.put(key + "=" + value);
            }
        }
        return new JSONObject().put("argv", argv).put("environment", env);
    }
    private LinuxApplicationLaunch() { }
}
