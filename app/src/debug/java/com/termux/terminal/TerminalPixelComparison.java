package com.termux.terminal;

import android.graphics.Bitmap;

/** Compares real Canvas output without a JNI call or diagnostic string per pixel. */
final class TerminalPixelComparison {
    private int[] expected = new int[0], actual = new int[0];

    int compare(Bitmap reference, int refX, int refY, Bitmap frame, int x, int y,
                int width, int height, String message) {
        if (width == 0 || height == 0) return 0;
        int count = Math.multiplyExact(width, height);
        if (expected.length < count) {
            expected = new int[count];
            actual = new int[count];
        }
        reference.getPixels(expected, 0, width, refX, refY, width, height);
        frame.getPixels(actual, 0, width, x, y, width, height);
        for (int i = 0; i < count; i++) {
            if (expected[i] != actual[i])
                throw new AssertionError(message + " at " + (x + i % width) + "," + (y + i / width));
        }
        return count;
    }
}
