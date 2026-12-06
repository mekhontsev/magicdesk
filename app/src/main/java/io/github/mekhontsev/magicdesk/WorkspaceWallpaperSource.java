package io.github.mekhontsev.magicdesk;

import android.app.WallpaperManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.Display;

/** Local source selection, independent of portable theme documents and the shared wallpaper file. */
record WorkspaceWallpaperSource(SharedPreferences preferences, String scope) {
    static final String PHONE = "workspace:phone";
    private static final WorkspaceWallpaperSource MANAGED_ONLY = new WorkspaceWallpaperSource(null, null);

    static boolean supportsAndroid(String scope, int displayId) {
        return PHONE.equals(scope) && displayId == Display.DEFAULT_DISPLAY;
    }

    static WorkspaceWallpaperSource forHost(Context context) {
        String scope = AppearanceStore.scope(context);
        var display = context.getDisplay();
        if (display == null || !supportsAndroid(scope, display.getDisplayId())) return MANAGED_ONLY;
        var wallpapers = context.getSystemService(WallpaperManager.class);
        if (wallpapers == null || !wallpapers.isWallpaperSupported()) return MANAGED_ONLY;
        return new WorkspaceWallpaperSource(context.getSharedPreferences("workspace-wallpaper-source",
                Context.MODE_PRIVATE), scope);
    }

    boolean available() { return preferences != null; }
    boolean usesAndroid() { return available() && preferences.getBoolean(scope, false); }

    void selectAndroid(boolean android) {
        if (usesAndroid() == android || !available()) return;
        var edit = preferences.edit();
        if (android) edit.putBoolean(scope, true); else edit.remove(scope);
        edit.apply();
    }

    void observe(UiSubscriptions.Scope lifetime, Runnable changed) {
        if (!available()) return;
        SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> {
            if (lifetime.isActive() && (key == null || scope.equals(key))) changed.run();
        };
        lifetime.acquire(() -> preferences.registerOnSharedPreferenceChangeListener(listener),
                () -> preferences.unregisterOnSharedPreferenceChangeListener(listener));
    }
}
