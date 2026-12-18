package io.github.mekhontsev.magicdesk;

import android.graphics.Bitmap;

final class CaptureScaling {
    /**
     * Scales a capture down to fit maxWidth x maxHeight, keeping its aspect ratio; 0 leaves that
     * edge unbounded. Returns the source when it already fits; otherwise recycles the source.
     */
    static Bitmap fit(final Bitmap source, final int maxWidth, final int maxHeight) {
        final int[] target = fittedSize(source.getWidth(), source.getHeight(), maxWidth, maxHeight);
        Bitmap current = source;
        try {
            // A single bilinear step from a large frame samples too few pixels; halve first.
            while (current.getWidth() / 2 >= target[0] && current.getHeight() / 2 >= target[1]) {
                current = replace(current, source, Bitmap.createScaledBitmap(
                        current, current.getWidth() / 2, current.getHeight() / 2, true));
            }
            if (current.getWidth() != target[0] || current.getHeight() != target[1]) {
                current = replace(current, source,
                        Bitmap.createScaledBitmap(current, target[0], target[1], true));
            }
        } catch (RuntimeException | OutOfMemoryError error) {
            if (current != source) current.recycle();
            throw error;
        }
        if (current != source) source.recycle();
        return current;
    }

    private static Bitmap replace(final Bitmap current, final Bitmap source, final Bitmap next) {
        if (current != source && current != next) current.recycle();
        return next;
    }

    /** The largest size within the bounds with the source aspect ratio, never larger than it. */
    static int[] fittedSize(final int width, final int height, final int maxWidth, final int maxHeight) {
        if (width < 1 || height < 1 || maxWidth < 0 || maxHeight < 0) {
            throw new IllegalArgumentException("invalid capture size");
        }
        double scale = 1.0;
        if (maxWidth > 0) scale = Math.min(scale, (double) maxWidth / width);
        if (maxHeight > 0) scale = Math.min(scale, (double) maxHeight / height);
        return new int[] {
                Math.max(1, (int) Math.round(width * scale)),
                Math.max(1, (int) Math.round(height * scale))};
    }

    private CaptureScaling() { }
}
