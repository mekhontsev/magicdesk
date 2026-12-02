package io.github.mekhontsev.magicdesk;

import android.content.Context;

/**
 * Whether the phone Desktop shows Android's system wallpaper instead of its own. System
 * navigation animations use that wallpaper, so the transition into Desktop keeps one image.
 */
final class SystemWallpaperPreference {
    private static final String PREFERENCES = "desktop_wallpaper";
    private static final String KEY = "system_wallpaper";

    private SystemWallpaperPreference() {}

    static boolean enabled(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .getBoolean(KEY, false);
    }

    static void set(Context context, boolean enabled) {
        context.getApplicationContext().getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY, enabled).apply();
    }
}
