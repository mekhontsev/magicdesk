package io.github.mekhontsev.magicdesk;

/**
 * Maps a perceptual slider position (0..1) to linear display brightness and back, using the
 * same hybrid log-gamma curve as Android's brightness slider, so equal slider steps look equal.
 */
final class BrightnessCurve {
    private static final float R = 0.5f;
    private static final float A = 0.17883277f;
    private static final float B = 0.28466892f;
    private static final float C = 0.55991073f;
    private static final float LINEAR_MAXIMUM = 12f;
    /** Settings.System.SCREEN_BRIGHTNESS spans 1..255 for the display's minimum..maximum. */
    static final int SETTING_MINIMUM = 1;
    static final int SETTING_MAXIMUM = 255;

    static float toLinear(float position, float minimum, float maximum) {
        final float value = clamp(position, 0, 1);
        final float linear = value <= R ? (value / R) * (value / R) : (float) Math.exp((value - C) / A) + B;
        return minimum + (maximum - minimum) * clamp(linear, 0, LINEAR_MAXIMUM) / LINEAR_MAXIMUM;
    }

    static float toPosition(float linear, float minimum, float maximum) {
        if (maximum <= minimum) return 0;
        final float normalized = clamp((linear - minimum) / (maximum - minimum), 0, 1) * LINEAR_MAXIMUM;
        final float position = normalized <= 1 ? R * (float) Math.sqrt(normalized) : A * (float) Math.log(normalized - B) + C;
        return clamp(position, 0, 1);
    }

    static int toSetting(float position) {
        return Math.round(toLinear(position, SETTING_MINIMUM, SETTING_MAXIMUM));
    }

    static float fromSetting(int value) {
        return toPosition(value, SETTING_MINIMUM, SETTING_MAXIMUM);
    }

    private static float clamp(float value, float minimum, float maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private BrightnessCurve() { }
}
