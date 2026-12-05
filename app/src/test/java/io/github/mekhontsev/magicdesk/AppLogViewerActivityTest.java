package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class AppLogViewerActivityTest {
    private static void append(AppLogBuffer pending, String text) {
        pending.append(text.toCharArray(), text.length());
    }
    @Test
    public void pendingTextKeepsTheNewestTranscriptTail() {
        final var pending = new AppLogBuffer(12);
        append(pending, "first\n");
        append(pending, "second\n");
        assertEquals("irst\nsecond\n", pending.drain());
        append(pending, "0123456789abcdef");
        assertEquals("456789abcdef", pending.drain());
    }

    @Test
    public void aBusyUiCannotAccumulateUnboundedPendingText() {
        final var pending = new AppLogBuffer(100);
        for (int index = 0; index < 10_000; index++) {
            append(pending, "log line\n");
            assertTrue(pending.size() <= 100);
        }
        assertTrue(pending.drain().endsWith("log line\n"));
    }

    @Test
    public void clippingExistingTextDoesNotSplitASurrogatePair() {
        final var pending = new AppLogBuffer(4);
        append(pending, "a\uD83D\uDE00b");
        append(pending, "cd");
        assertEquals("bcd", pending.drain());
    }

    @Test
    public void clippingAnOversizedChunkDoesNotSplitASurrogatePair() {
        final var pending = new AppLogBuffer(3);
        append(pending, "old");
        append(pending, "a\uD83D\uDE00bc");
        assertEquals("bc", pending.drain());
        append(pending, "x\uD83D");
        append(pending, "\uDE00bc");
        assertEquals("bc", pending.drain());
    }

    @Test
    public void pendingTextRequiresPositiveCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new AppLogBuffer(0));
    }

    @Test public void visibleTrimPreservesWholeLinesAtTheBoundaryAndNeverErasesALongLastLine() {
        assertEquals(2, AppLogBuffer.displayCut("a\nb\nc\n", 4));
        assertEquals(4, AppLogBuffer.displayCut("abc\nd\n", 4));
        assertEquals(2, AppLogBuffer.displayCut("abcde\n", 4));
        assertEquals(3, AppLogBuffer.displayCut("a\uD83D\uDE00bc", 3));
        assertEquals(0, AppLogBuffer.displayCut("abcd", 4));
    }

    @Test
    public void clearDiscardsQueuedOutputBeforeClearingTheView() throws IOException {
        final String source = Files.readString(Path.of(
                "src/main/java/io/github/mekhontsev/magicdesk/AppLogViewerActivity.java"));
        final String clear = source.substring(source.indexOf("private void clearOutput()"),
                source.indexOf("private void drainPending()"));
        assertTrue(source.contains("view -> clearOutput()"));
        assertTrue(clear.contains("synchronized (mPendingLock)"));
        RuntimeSourceFixture.assertOrder(clear, "mPending.clear()", "mOutput.setText(\"\")");
    }
}
