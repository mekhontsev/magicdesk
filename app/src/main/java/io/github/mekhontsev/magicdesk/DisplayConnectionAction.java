package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONException;
import org.json.JSONObject;

/** One opt-in action. Never persists an output address, a command line or a live workspace. */
sealed interface DisplayConnectionAction {
    enum Choice implements DisplayConnectionAction {
        NONE(R.string.hardware_off), RESUME(R.string.connection_resume),
        DESKTOP(R.string.display_start), PORTABLE(R.string.display_start_portable);
        final int label;
        Choice(int label) { this.label = label; }
        @Override public String title(Context context) { return context.getString(label); }
    }

    record AndroidApp(String name, AppReference reference) implements DisplayConnectionAction {
        public AndroidApp {
            if (name.isBlank() || reference == null || !reference.hostedRecipe.isEmpty())
                throw new IllegalArgumentException("Invalid launcher application");
        }
        @Override public String title(Context context) { return name; }
    }

    record LinuxApp(String name, LauncherTarget target, String recipe)
            implements DisplayConnectionAction, LauncherEntries.Lookup {
        public LinuxApp {
            if (name.isBlank() || target.source().equals("environment") || !recipe.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid graphical application");
        }
        @Override public boolean accepts(DesktopApplicationShortcut shortcut) {
            return shortcut.graphics != null && recipe.equals(ApplicationRecipeKey.of(shortcut,
                    target.path(), target.termuxPackage()));
        }
        @Override public String title(Context context) { return name; }
    }

    String title(Context context);

    static DisplayConnectionAction application(Context context, StartMenuEntry item) {
        if (item.app != null) {
            AppProfile.requireCurrent(context, item.app.identity);
            return new AndroidApp(item.label, item.app.reference);
        }
        var entry = item.desktopApplication;
        var target = LauncherEntries.capture(context, entry, null);
        var shortcut = entry.configured(context);
        if (shortcut.graphics == null) throw new IllegalArgumentException("Expected a graphical application");
        String label = item.label + " (" + context.getString(shortcut.execBackend.title()) + ")";
        return new LinuxApp(label, target, ApplicationRecipeKey.of(shortcut, target.path(), target.termuxPackage()));
    }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("display_connection", Context.MODE_PRIVATE);
    }

    static DisplayConnectionAction read(Context context) {
        try {
            return decode(preferences(context).getString("action", ""));
        } catch (JSONException | RuntimeException error) {
            CompatibilityDiagnostics.record("DISPLAY-ACTION-001", "Invalid display connection action", "", error);
            return Choice.NONE;
        }
    }

    static void save(Context context, DisplayConnectionAction action) {
        try {
            preferences(context).edit().putString("action", encode(action)).apply();
        } catch (JSONException error) { throw new IllegalArgumentException(error); }
    }

    static String encode(DisplayConnectionAction action) throws JSONException {
        if (action instanceof Choice choice) return choice == Choice.NONE ? "" : choice.name();
        if (action instanceof AndroidApp app) return new JSONObject().put("name", app.name())
                .put("android", app.reference().persistentKey()).toString();
        LinuxApp app = (LinuxApp) action;
        return new JSONObject().put("name", app.name()).put("entry", app.target().json())
                .put("recipe", app.recipe()).toString();
    }

    static DisplayConnectionAction decode(String value) throws JSONException {
        if (value.isEmpty()) return Choice.NONE;
        if (!value.startsWith("{")) return Choice.valueOf(value);
        var json = new JSONObject(value);
        if (json.has("android")) return new AndroidApp(json.getString("name"),
                AppReference.fromPersistentKey(json.getString("android")));
        return new LinuxApp(json.getString("name"), LauncherTarget.parse(json.getJSONObject("entry")),
                json.getString("recipe"));
    }
}
