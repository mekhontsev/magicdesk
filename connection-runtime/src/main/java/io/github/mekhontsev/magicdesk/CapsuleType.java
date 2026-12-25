package io.github.mekhontsev.magicdesk;

import org.json.JSONException;
import org.json.JSONObject;

/** Signed APK identity, never inferred from the current contents of app data. */
public enum CapsuleType {
    LINUX, NATIVE;

    public static CapsuleType fromConfiguration(JSONObject config) throws JSONException {
        if (config.getInt("format") != 1) throw new JSONException("Unsupported capsule configuration");
        // Original Linux packages predate the type field.
        return config.has("type") ? valueOf(config.getString("type")) : LINUX;
    }
}
