package com.termux.terminal;

/** Current terminal colors (if different from default). */
public final class TerminalColors {

    private final int[] mDefaultColors = TerminalColorScheme.newPalette();
    private final boolean[] mOverrides = new boolean[TextStyle.NUM_INDEXED_COLORS];

    /**
     * The current terminal colors, which are normally set from the color theme, but may be set dynamically with the OSC
     * 4 control sequence.
     */
    public final int[] mCurrentColors = new int[TextStyle.NUM_INDEXED_COLORS];

    /** Create a new instance with default colors from the theme. */
    public TerminalColors() {
        reset();
    }

    /** Reset a particular indexed color with the default color from the color theme. */
    public boolean reset(int index) {
        boolean changed = mCurrentColors[index] != mDefaultColors[index];
        mOverrides[index] = false;
        mCurrentColors[index] = mDefaultColors[index];
        return changed;
    }

    /** Reset all indexed colors with the default color from the color theme. */
    public void reset() {
        java.util.Arrays.fill(mOverrides, false);
        System.arraycopy(mDefaultColors, 0, mCurrentColors, 0, TextStyle.NUM_INDEXED_COLORS);
    }

    /** Update this terminal's theme without replacing a program's explicit OSC color. */
    public boolean setDefaultColor(int index, int color) {
        mDefaultColors[index] = color;
        if (mOverrides[index] || mCurrentColors[index] == color) return false;
        mCurrentColors[index] = color;
        return true;
    }

    /** X11 numeric RGB specification as opaque ARGB, or zero if invalid. */
    static int parse(String spec) {
        boolean scaled = spec.startsWith("rgb:");
        int start = scaled ? 4 : 1;
        int digits = spec.length() - start;
        if (!scaled && (!spec.startsWith("#") || digits % 3 != 0)) return 0;
        int rgb = 0xff000000;
        for (int component = 0; component < 3; component++) {
            int end = scaled ? (component < 2 ? spec.indexOf('/', start) : spec.length()) : start + digits / 3;
            int width = end - start;
            if (width < 1 || width > 4) return 0;
            int value = 0;
            for (int i = start; i < end; i++) {
                char c = spec.charAt(i);
                int digit;
                if (c >= '0' && c <= '9') digit = c - '0';
                else if (c >= 'a' && c <= 'f') digit = c - 'a' + 10;
                else if (c >= 'A' && c <= 'F') digit = c - 'A' + 10;
                else return 0;
                value = (value << 4) | digit;
            }
            // rgb: scales each component independently; # specifies its high bits.
            int bits = width * 4;
            int channel = scaled ? (int)(value * 65535L / ((1 << bits) - 1)) >>> 8
                    : (value << (16 - bits)) >>> 8;
            rgb |= channel << (16 - 8 * component);
            start = scaled ? end + 1 : end;
        }
        return rgb;
    }

    /** Try parse a color from a text parameter and into a specified index. */
    public boolean tryParseColor(int intoIndex, String textParameter) {
        int c = parse(textParameter);
        if (c == 0) return false;
        boolean changed = mCurrentColors[intoIndex] != c;
        mOverrides[intoIndex] = true;
        mCurrentColors[intoIndex] = c;
        return changed;
    }

}
