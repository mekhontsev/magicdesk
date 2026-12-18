package io.github.mekhontsev.magicdesk;

import android.graphics.Bitmap;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** SHA-256 of big-endian width, height and packed ARGB, independent of stride and PNG metadata. */
final class CaptureFingerprint {
    static final int BYTES = 32;

    static byte[] digest(Bitmap image) {
        return digest(image.getWidth(), image.getHeight(), (pixels, y, rows) ->
                image.getPixels(pixels, 0, image.getWidth(), 0, y, image.getWidth(), rows));
    }

    interface Reader { void read(int[] pixels, int y, int rows); }

    static byte[] digest(int width, int height, Reader reader) {
        final MessageDigest hash;
        try { hash = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        hash.update(ByteBuffer.allocate(8).putInt(width).putInt(height).array());
        int rows = Math.min(height, Math.max(1, 16384 / width));
        int[] pixels = new int[rows * width];
        var bytes = ByteBuffer.allocate(pixels.length * 4);
        var ints = bytes.asIntBuffer();
        for (int y = 0; y < height; y += rows) {
            int count = Math.min(rows, height - y);
            reader.read(pixels, y, count);
            ints.rewind();
            ints.put(pixels, 0, count * width);
            hash.update(bytes.array(), 0, count * width * 4);
        }
        return hash.digest();
    }

    private CaptureFingerprint() { }
}
