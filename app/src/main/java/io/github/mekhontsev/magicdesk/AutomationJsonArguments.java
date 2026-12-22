package io.github.mekhontsev.magicdesk;

import org.json.JSONObject;

/** Argument contracts shared by the automation adapters. */
final class AutomationJsonArguments {
    private AutomationJsonArguments() {
    }

    static AppIdentity requiredApplication(
            final android.content.Context context, final JSONObject arguments) {
        final AppIdentity application = AppIdentity.fromPersistentKey(
                arguments == null ? null : arguments.optString("appIdentity", null));
        AppProfile.requireCurrent(context, application);
        return application;
    }

    static AppLaunchTarget applicationTarget(
            final AppIdentity application, final JSONObject arguments) {
        final String componentValue = arguments.optString("component", "").trim();
        if (componentValue.isEmpty()) {
            return AppLaunchTarget.packageDefault(application.packageName);
        }
        final android.content.ComponentName component =
                android.content.ComponentName.unflattenFromString(componentValue);
        if (component == null || !application.packageName.equals(component.getPackageName())) {
            throw new IllegalArgumentException("component must belong to application");
        }
        return AppLaunchTarget.explicit(application.packageName, component.getClassName(),
                android.content.Intent.ACTION_MAIN);
    }

    static String identifier(String field, String id) {
        if (!id.matches("[a-zA-Z0-9_-]{16,64}"))
            throw new IllegalArgumentException(field + " must have 16-64 letters, digits, underscores or hyphens");
        return id;
    }

    static int requiredInt(final JSONObject object, final String key) {
        final long value = requiredLong(object, key);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(key + " is out of range");
        }
        return (int) value;
    }

    static int optionalInt(JSONObject object, String key, int fallback) {
        return object == null || !object.has(key) ? fallback : requiredInt(object, key);
    }

    static long requiredLong(final JSONObject object, final String key) {
        if (object == null || !object.has(key)) {
            throw new IllegalArgumentException(key + " is required");
        }
        return JsonNumbers.exactLong(object.opt(key), key);
    }

    static long optionalLong(JSONObject object, String key, long fallback) {
        return object == null || !object.has(key) ? fallback : requiredLong(object, key);
    }
}
