package io.github.mekhontsev.magicdesk;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** First presentation of each numbered frame from the native pacing client. Main looper only. */
final class WaylandPacingSamples {
    static final int MIN_WIDTH = 24, MIN_HEIGHT = 44;
    private final List<Double> delays = new ArrayList<>();
    private long lastSequence;

    void observe(ByteBuffer pixels, int rowStride, int pixelStride, long now) {
        long sequence = read(pixels, rowStride, pixelStride, 8, 4);
        if (sequence <= lastSequence) return;
        long sent = read(pixels, rowStride, pixelStride, 0, 8);
        if (sent <= 0 || sent > now || now - sent >= TimeUnit.SECONDS.toNanos(10)) return;
        lastSequence = sequence;
        delays.add((now - sent) / 1e6);
    }

    private static long read(ByteBuffer pixels, int rowStride, int pixelStride, int first, int count) {
        long value = 0;
        for (int i = 0; i < count; ++i) {
            int channel = first + i;
            int offset = 42 * rowStride + (10 + channel / 3 * 4) * pixelStride + channel % 3;
            value |= (long)(pixels.get(offset) & 255) << (8 * i);
        }
        return value;
    }

    List<Double> snapshot() { return List.copyOf(delays); }
}
