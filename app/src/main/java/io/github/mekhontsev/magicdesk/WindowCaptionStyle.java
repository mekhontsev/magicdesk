package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.view.WindowInsetsController;

/**
 * Optional caption presentation for MagicDesk's own windows (built-in tools and Linux window hosts).
 * Android keeps drawing the caption, its controls and its drag/resize handling; INTEGRATED only makes
 * the caption background transparent so the window's own background continues underneath it.
 */
enum WindowCaptionStyle {
    SYSTEM, INTEGRATED;

    private static final String PREFERENCES = "window-captions";
    private static final String KEY = "style";

    static boolean supported() { return Build.VERSION.SDK_INT >= 35; }

    static WindowCaptionStyle get(Context context) {
        final String value = context.getApplicationContext().getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .getString(KEY, SYSTEM.name());
        try { return valueOf(value); } catch (IllegalArgumentException invalid) { return SYSTEM; }
    }

    static void set(Context context, WindowCaptionStyle style) {
        context.getApplicationContext().getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit().putString(KEY, style.name()).apply();
        DesktopTaskDescription.refresh();
    }

    /** Appearance bits for this style; {@code background} decides light or dark caption controls. */
    static int appearance(WindowCaptionStyle style, int background) {
        if (style != INTEGRATED) return 0;
        final boolean light = android.graphics.Color.luminance(background) > 0.5f;
        return WindowInsetsController.APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND
                | (light ? WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS : 0);
    }

    static void apply(Activity activity, int appearance) {
        if (!supported()) return;
        final WindowInsetsController controller = activity.getWindow().getInsetsController();
        if (controller == null) return;
        controller.setSystemBarsAppearance(appearance,
                WindowInsetsController.APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND
                        | WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS);
    }
}
