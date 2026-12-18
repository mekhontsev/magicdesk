package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Build;
import android.view.WindowInsets;
import android.view.WindowManager;

/** Logical UI scale, independent of toolkit quantization, client hints and rendered buffers. */
final class HostedUiScale {
    private HostedUiScale() { }

    static double adjust(double automatic, int percent) {
        if (!Double.isFinite(automatic) || automatic <= 0 || !AppPresentationProfile.isValidScale(percent))
            throw new IllegalArgumentException("Invalid hosted interface scale");
        return Math.max(0.25, Math.min(16, automatic * percent / 100.0));
    }

    record Area(int width, int height, float automatic) {
        float adjusted(int percent) { return (float) adjust(automatic, percent); }
    }

    static Area measure(Context context) {
        var resources = context.getResources();
        int density = resources.getConfiguration().densityDpi;
        int width, height;
        if (hasWindow(context)) {
            var metrics = context.getSystemService(WindowManager.class).getMaximumWindowMetrics();
            var bounds = metrics.getBounds();
            // Captions, the IME and the current task bounds belong to the window, not the monitor.
            var insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars() | WindowInsets.Type.displayCutout());
            width = bounds.width() - insets.left - insets.right;
            height = bounds.height() - insets.top - insets.bottom;
        } else {
            // A session started without a display target has no window service yet.
            var display = resources.getDisplayMetrics();
            width = display.widthPixels;
            height = display.heightPixels;
        }
        width = Math.max(1, width);
        height = Math.max(1, height);
        return new Area(width, height, resolve(density, width, height));
    }

    private static boolean hasWindow(Context context) {
        if (Build.VERSION.SDK_INT >= 31) return context.isUiContext();
        try { return context.getDisplay() != null; }
        catch (UnsupportedOperationException notDisplayBound) { return false; }
    }

    static float resolve(int density, int width, int height) {
        if (density <= 0 || width <= 0 || height <= 0)
            throw new IllegalArgumentException("Invalid hosted display geometry");
        float desired = Math.max(1, Math.min(8, density / 160f));
        float fitting = Math.min(Math.min(width, height) / 600f, Math.max(width, height) / 800f);
        return Math.max(1, Math.min(desired, fitting));
    }
}
