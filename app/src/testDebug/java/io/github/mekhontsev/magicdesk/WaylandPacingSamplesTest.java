package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.Test;

public final class WaylandPacingSamplesTest {
    @Test public void repeatedPresentationIsNotAnotherFrame() {
        var samples = new WaylandPacingSamples();
        var pixels = ByteBuffer.allocate(256 * 44);
        record(samples, pixels, 0, 1, 2);
        record(samples, pixels, 1, 1_000_000, 2_000_000);
        record(samples, pixels, 1, 1_100_000, 7_000_000);
        record(samples, pixels, 8, 99_000_000, 8_000_000);
        record(samples, pixels, 3, 4_000_000, 6_000_000);
        record(samples, pixels, 2, 6_000_000, 6_500_000);
        assertEquals(List.of(1.0, 2.0), samples.snapshot());
    }

    private static void record(WaylandPacingSamples samples, ByteBuffer pixels, int sequence, long sent, long now) {
        for (int i = 0; i < 4; ++i) for (int channel = 0; channel < 3; ++channel) {
            int b = 3 * i + channel;
            pixels.put(42 * 256 + (10 + 4 * i) * 4 + channel,
                    (byte)(b < 8 ? sent >>> (8 * b) : sequence >>> (8 * (b - 8))));
        }
        samples.observe(pixels, 256, 4, now);
    }
}
