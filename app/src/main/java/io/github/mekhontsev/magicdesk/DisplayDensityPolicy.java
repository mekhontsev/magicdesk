package io.github.mekhontsev.magicdesk;

final class DisplayDensityPolicy {
    static final int MIN_DPI = 96;
    static final int DPI_STEP = 4;

    private static final int TARGET_SHORT_SIDE_DP = 1080;
    private static final int BASE_DPI = 160;
    private static final int FALLBACK_EXTERNAL_DPI = 192;
    private static final float MIN_BUILT_IN_SCALE = 0.85f;

    private DisplayDensityPolicy() {
    }

    static int recommendedExternalDpi(
            final int widthPixels,
            final int heightPixels,
            final int maximum) {
        if (widthPixels <= 0 || heightPixels <= 0) {
            return snapDpi(FALLBACK_EXTERNAL_DPI, maximum);
        }
        final int shortSidePixels = Math.min(widthPixels, heightPixels);
        final float proportional =
                shortSidePixels * BASE_DPI / (float) TARGET_SHORT_SIDE_DP;
        final int calculated =
                Math.round(proportional / DPI_STEP) * DPI_STEP;
        return snapDpi(calculated, maximum);
    }

    /**
     * Desktop on the built-in screen gets the same laptop-like space as an external display,
     * but never less than Android's smallest display-size step (85%) of the screen's own
     * density, so small screens stay legible.
     */
    static int recommendedBuiltInDpi(
            final int widthPixels,
            final int heightPixels,
            final int systemDpi) {
        final int floor = snapDpi(
                Math.round(systemDpi * MIN_BUILT_IN_SCALE), systemDpi);
        return Math.max(floor,
                recommendedExternalDpi(widthPixels, heightPixels, systemDpi));
    }

    static int snapDpi(final int dpi, final int maximum) {
        final int safeMaximum = Math.max(MIN_DPI, maximum);
        final int clamped = Math.max(MIN_DPI, Math.min(safeMaximum, dpi));
        if (clamped == safeMaximum) {
            return safeMaximum;
        }
        final int snapped = MIN_DPI
                + Math.round((clamped - MIN_DPI) / (float) DPI_STEP)
                        * DPI_STEP;
        return Math.min(safeMaximum, snapped);
    }
}
