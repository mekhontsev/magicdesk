package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;

/** A console or catalog entry can override either field without freezing the other. */
final class GuestSessionPreferences {
    private final GuestSessionSettings defaults;
    private final GuestSessionSettings entry;
    private final GuestSessionOptions preset;

    static boolean guestPath(String path) { return path != null && path.startsWith("/magicdesk-guest/"); }

    static GuestSessionPreferences console(Context context, GuestEnvironmentCatalog.Entry entry) {
        return new GuestSessionPreferences(context, entry.backend(), entry.store(), "console:" + entry.store(), "");
    }

    GuestSessionPreferences(Context context, DesktopExecBackend backend, String store, String source, String user) {
        var execution = new CommandExecution(context, backend);
        defaults = GuestLaunchSettings.sessions(context, execution, store);
        String scope = guestPath(source) || source.startsWith("console:") ? execution.scope
                : GuestLaunchSettings.scope(execution, store);
        entry = source.isEmpty() ? null : new GuestSessionSettings(context, scope + "|" + source);
        preset = new GuestSessionOptions(user, GuestSessionOptions.Services.INHERIT);
    }

    GuestSessionOptions resolve() {
        var inherited = preset.over(defaults.defaults());
        return entry == null ? inherited : entry.resolve(inherited);
    }

    void showDefaults(Activity activity, String title) {
        defaults.showDefaults(UiDialogs.builder(activity).setTitle(title));
    }

    void show(Activity activity, String title) {
        entry.show(UiDialogs.builder(activity).setTitle(title), preset.over(defaults.defaults()));
    }
}
