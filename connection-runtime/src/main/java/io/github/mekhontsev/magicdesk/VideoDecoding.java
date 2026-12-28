package io.github.mekhontsev.magicdesk;

import android.content.Context;

/** New Linux launches only. Each Android package owns its own choice. */
public final class VideoDecoding {
    private static final String KEY = "hardware-video-decoding";

    private VideoDecoding() { }

    public static boolean enabled(Context context) {
        return context.getSharedPreferences("graphics", Context.MODE_PRIVATE).getBoolean(KEY, true);
    }

    public static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences("graphics", Context.MODE_PRIVATE).edit().putBoolean(KEY, enabled).apply();
    }
}
