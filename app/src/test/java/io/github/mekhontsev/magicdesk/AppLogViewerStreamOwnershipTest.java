package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class AppLogViewerStreamOwnershipTest {
    @Test public void partialLineReachesTheUiBeforeEofWithoutInventingANewline() throws Exception {
        RuntimeSourceFixture.verify("""
                boolean mDestroyed, mStarting;
                ShellStreamHandle mStream;
                final StringBuilder received = new StringBuilder();
                static final java.nio.charset.Charset UTF_8 = java.nio.charset.StandardCharsets.UTF_8;
                record ShellStreamHandle(InputStream inputStream) {}
                static class R { static class string { static final int app_logs_stopped = 1; } }
                static class Status { void setText(int ignored) {} }
                final Status mStatus = new Status();
                void runOnUiThread(Runnable action) { action.run(); }
                void updateToggle() {}
                void enqueue(ShellStreamHandle stream, char[] chunk, int count) {
                    received.append(chunk, 0, count);
                }
                public static void verify() throws IOException {
                    Fixture f = new Fixture();
                    var input = new InputStream() {
                        boolean sent;
                        public int read() { throw new AssertionError("unexpected single-byte read"); }
                        public int read(byte[] b, int off, int len) {
                            if (!sent) { sent = true; b[off] = 'x'; return 1; }
                            check("x".contentEquals(f.received), "reader waited for newline or EOF");
                            return -1;
                        }
                    };
                    f.mStream = new ShellStreamHandle(input);
                    f.readStream(f.mStream);
                    check("x".contentEquals(f.received) && f.mStream == null,
                            "EOF changed transcript or retained stream");
                }
                """ + RuntimeSourceFixture.methods("AppLogViewerActivity", "readStream")
                        .replace("StandardCharsets.UTF_8", "UTF_8"));
    }
    @Test
    public void theWorkerOwnsTheHandleAcrossEofAndReadFailure() throws IOException {
        final String source = source();
        final String start = between(source, "private void startStream()", "private int packageUid()");
        assertTrue(start.contains("try (ShellStreamHandle stream = ShellAccess.openOwnedStream("));
        assertTrue(start.contains("readStream(stream);\n                }\n            } catch"));
    }

    @Test
    public void stoppingAndAdoptingAStreamShareTheGenerationLock() throws IOException {
        final String source = source();
        final String start = between(source, "private void startStream()", "private int packageUid()");
        final String stop = between(source, "private void closeStream()", "private void updateToggle()");
        assertTrue(start.contains("synchronized (mStreamLock)"));
        RuntimeSourceFixture.assertOrder(start, "generation != mStreamGeneration.get()", "mStream = stream;");
        assertTrue(stop.contains("synchronized (mStreamLock)"));
        assertTrue(stop.contains("mStreamGeneration.incrementAndGet();"));
        assertTrue(stop.contains("mStream = null;"));
        RuntimeSourceFixture.assertOrder(stop, "mStream = null;", "stream.close();");
    }

    @Test
    public void anOldReaderCannotClearANewerStream() throws IOException {
        final String completion = between(source(), "private void readStream(", "private void enqueue(");
        assertTrue(completion.contains("if (mStream == stream)"));
    }

    private static String source() throws IOException {
        return Files.readString(Path.of(
                "src/main/java/io/github/mekhontsev/magicdesk/AppLogViewerActivity.java"));
    }

    private static String between(final String source, final String start, final String end) {
        final int first = source.indexOf(start);
        final int last = source.indexOf(end, first + start.length());
        assertTrue("method boundaries exist", first >= 0 && last > first);
        return source.substring(first, last);
    }
}
