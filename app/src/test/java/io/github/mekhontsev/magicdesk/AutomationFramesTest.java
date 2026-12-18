package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;

public final class AutomationFramesTest {
    private static final String HASH = "a".repeat(64);

    @Test public void frameIdentityIncludesDimensionsAndEveryRow() throws Exception {
        CaptureFingerprint.Reader black = (pixels, y, count) -> java.util.Arrays.fill(pixels, 0xff000000);
        var digest = CaptureFingerprint.digest(1024, 17, black);
        assertFalse(java.util.Arrays.equals(digest, CaptureFingerprint.digest(17, 1024, black)));
        assertFalse(java.util.Arrays.equals(digest, CaptureFingerprint.digest(1024, 17, (pixels, y, count) -> {
            black.read(pixels, y, count);
            if (y + count == 17) pixels[count * 1024 - 1]++;
        })));
    }

    @Test public void unchangedOutputWaitsForRevisionAndReturnsNoImageOnTimeout() throws Exception {
        var options = AutomationFrames.parse(new JSONObject().put("ifChangedSince", HASH).put("timeoutMillis", 500));
        assertFalse(options.output().needsImage(HASH));
        var result = options.observe(() -> new AutomationFrames.Frame(new JSONObject().put("frameSequence", 8), HASH, null),
                (sequence, remaining) -> { assertEquals(8, sequence); return false; });
        assertTrue(result.data.getBoolean("timedOut"));
        assertFalse(result.data.getBoolean("changed"));
        assertNull(result.image);
    }

    @Test public void shortDisplayWaitStillChecksPixelsAfterWaiting() throws Exception {
        var options = AutomationFrames.parse(new JSONObject().put("ifChangedSince", HASH)
                .put("timeoutMillis", 100).put("metadataOnly", true));
        var count = new java.util.concurrent.atomic.AtomicInteger();
        var result = options.observe(() -> new AutomationFrames.Frame(new JSONObject(),
                count.incrementAndGet() == 1 ? HASH : "b".repeat(64), null), null);
        assertEquals(2, count.get());
        assertTrue(result.data.getBoolean("changed"));
        assertFalse(result.data.getBoolean("timedOut"));
    }

    @Test public void newFrameDoesNotNecessarilyChangeSelectedPixels() throws Exception {
        var options = AutomationFrames.parse(new JSONObject().put("ifChangedSince", HASH).put("timeoutMillis", 1000)
                .put("metadataOnly", true));
        var count = new java.util.concurrent.atomic.AtomicInteger();
        var result = options.observe(() -> new AutomationFrames.Frame(
                new JSONObject().put("frameSequence", count.incrementAndGet()),
                count.get() < 3 ? HASH : "b".repeat(64), null), (sequence, left) -> true);
        assertEquals(3, count.get());
        assertTrue(result.data.getBoolean("changed"));
        assertFalse(result.data.getBoolean("timedOut"));
        assertFalse(result.data.getBoolean("imageIncluded"));
        assertThrows(IllegalArgumentException.class, () -> AutomationFrames.parse(new JSONObject("{timeoutMillis:50}")));
        assertThrows(IllegalArgumentException.class, () -> AutomationFrames.parse(new JSONObject("{ifChangedSince:bad}")));
    }
}
