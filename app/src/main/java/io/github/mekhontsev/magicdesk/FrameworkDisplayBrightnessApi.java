package io.github.mekhontsev.magicdesk;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** DisplayManager's linear brightness domain, independent of vendor slider ranges. */
final class FrameworkDisplayBrightnessApi {
    private final Object mManager;
    private final Method mRead;
    private final Method mWrite;
    private final Field mBrightness;
    private final Field mMinimum;
    private final Field mMaximum;

    /** Current linear brightness and the display's adjustable range, in DisplayManager units. */
    record Level(float value, float minimum, float maximum) { }

    FrameworkDisplayBrightnessApi() throws ReflectiveOperationException {
        final Class<?> manager = Class.forName("android.hardware.display.DisplayManagerGlobal");
        mManager = manager.getMethod("getInstance").invoke(null);
        mRead = manager.getMethod("getBrightnessInfo", int.class);
        mWrite = manager.getMethod("setBrightness", int.class, float.class);
        final Class<?> info = Class.forName("android.hardware.display.BrightnessInfo");
        mBrightness = info.getField("brightness");
        mMinimum = info.getField("brightnessMinimum");
        mMaximum = info.getField("brightnessMaximum");
    }

    void preserveCurrentBrightness(final int displayId) throws ReflectiveOperationException {
        final Object info = mRead.invoke(mManager, displayId);
        if (info == null) throw new IllegalStateException("display brightness is unavailable");
        final float brightness = mBrightness.getFloat(info);
        if (!Float.isFinite(brightness) || brightness < 0 || brightness > 1) {
            throw new IllegalStateException("display brightness is outside the supported range");
        }
        // Populate the manual setting before changing mode; never convert to a 0..255 slider.
        mWrite.invoke(mManager, displayId, brightness);
    }

    /** Returns null when the display does not report an adjustable brightness. */
    Level read(final int displayId) throws ReflectiveOperationException {
        final Object info = mRead.invoke(mManager, displayId);
        if (info == null) return null;
        final float value = mBrightness.getFloat(info);
        final float minimum = mMinimum.getFloat(info);
        final float maximum = mMaximum.getFloat(info);
        if (!Float.isFinite(value) || !Float.isFinite(minimum) || !Float.isFinite(maximum) || maximum <= minimum) return null;
        return new Level(value, minimum, maximum);
    }

    void write(final int displayId, final float brightness) throws ReflectiveOperationException {
        final Level level = read(displayId);
        if (level == null) throw new IllegalStateException("display brightness is unavailable");
        mWrite.invoke(mManager, displayId, Math.max(level.minimum(), Math.min(level.maximum(), brightness)));
    }
}
