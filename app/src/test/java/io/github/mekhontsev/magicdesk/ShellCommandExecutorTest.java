package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;

public final class ShellCommandExecutorTest {
    private static final String MARKER = "__MAGICDESK_TEST__";

    @Test public void failedWindowRetainsOnlyItsStartupStderrWithoutACommandBoundary() throws Exception {
        HostedLaunchDiagnostics.clear();
        try {
            var launch = new HostedLaunchDiagnostics(false);
            var frames = new ByteArrayOutputStream();
            frame(frames, ShellCommandOutput.STDOUT, "document contents\n");
            frame(frames, ShellCommandOutput.STDERR, "Weston starting\nAuthorization: Bear");
            frame(frames, ShellCommandOutput.STDERR, "er private-value\n");
            frame(frames, ShellCommandOutput.STDERR, "API_KEY=" + "x".repeat(8170) + "value-tail");
            frame(frames, ShellCommandOutput.STDERR, "\nMesa: swapchain failed\r\n");
            var input = new ByteArrayInputStream(frames.toByteArray());
            assertThrows(ShellCommandOutput.Failure.class, () -> ShellCommandOutput.read(input, MARKER, launch));
            launch.failed(GraphicalProtocol.WAYLAND, "window timeout");
            launch.stderr("late".getBytes(StandardCharsets.UTF_8), 0, 4);
            var unrelated = new HostedLaunchDiagnostics(false);
            unrelated.stderr("other".getBytes(StandardCharsets.UTF_8), 0, 5);
            unrelated.discard();
            unrelated.failed(GraphicalProtocol.X11, "cancelled");
            var report = new StringBuilder();
            HostedLaunchDiagnostics.appendLocalReport(report);
            String text = report.toString();
            assertTrue(text.contains("wayland | window timeout"));
            assertTrue(text.contains("Weston starting") && text.contains("output truncated"));
            assertTrue(text.contains("Mesa: swapchain failed") && text.contains("[redacted]"));
            assertFalse(text.contains("private-value") || text.contains("value-tail") || text.contains("document contents"));
            assertFalse(text.contains("late") || text.contains("other") || text.contains("\r"));
            assertTrue(text.length() < 9000);
        } finally { HostedLaunchDiagnostics.clear(); }
        var cleared = new StringBuilder();
        HostedLaunchDiagnostics.appendLocalReport(cleared);
        assertEquals(0, cleared.length());
    }

    @Test public void cancellationDuringOpenRevokesOnlyThatCommand() throws Exception { pendingOpen(false); }
    @Test public void closingDuringOpenRevokesTheSession() throws Exception { pendingOpen(true); }

    private static void pendingOpen(boolean closing) throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var workers = java.util.concurrent.Executors.newFixedThreadPool(2);
        var opens = new java.util.concurrent.atomic.AtomicInteger();
        var closes = new java.util.concurrent.atomic.AtomicInteger();
        var writes = new java.util.concurrent.atomic.AtomicInteger();
        var shell = new ShellCommandExecutor(MARKER, () -> {
            if (opens.incrementAndGet() == 1) {
                entered.countDown();
                try { if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new IOException("open timed out"); }
                catch (InterruptedException error) { throw new IOException(error); }
            }
            return new CommandStream() {
                public InputStream inputStream() throws IOException {
                    var replies = new ByteArrayOutputStream();
                    frame(replies, 33, end(0)); frame(replies, 34, end(0));
                    return new ByteArrayInputStream(replies.toByteArray());
                }
                public void writeLine(String command) { writes.incrementAndGet(); }
                public void close() { closes.incrementAndGet(); }
            };
        });
        try {
            var first = workers.submit(() -> shell.execute("first", null));
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS));
            workers.submit(() -> { if (closing) shell.close(); else shell.cancelCurrent(); })
                    .get(2, java.util.concurrent.TimeUnit.SECONDS);
            release.countDown();
            var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> first.get(2, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof IOException);
            assertEquals(1, closes.get());
            assertEquals(0, writes.get());
            if (closing) assertThrows(IOException.class, () -> shell.execute("second", null));
            else assertEquals(0, shell.execute("second", null).exitCode());
            assertEquals(closing ? 0 : 1, writes.get());
        } finally {
            release.countDown();
            shell.close();
            workers.shutdownNow();
        }
    }

    @Test public void progressLinesAreCompleteBeforeTheNextFrameOrExit() throws Exception {
        var frames = new ByteArrayOutputStream();
        frame(frames, 33, "ready\n");
        frame(frames, 34, "progress\n");
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        var input = new ByteArrayInputStream(frames.toByteArray()) {
            @Override public int read() {
                if (available() == 0) {
                    // The writer is waiting for the reader, before exit or another output frame.
                    assertEquals("ready\n", out.toString(StandardCharsets.UTF_8));
                    assertEquals("progress\n", err.toString(StandardCharsets.UTF_8));
                }
                return super.read();
            }
        };
        var failure = assertThrows(ShellCommandOutput.Failure.class, () -> ShellCommandOutput.read(input, MARKER,
                new ShellCommandOutput.Sink() {
                    public void write(byte[] b, int o, int n) { out.write(b, o, n); }
                    public void stderr(byte[] b, int o, int n) { err.write(b, o, n); }
                }));
        assertEquals("progress\n", failure.stderr);
    }

    @Test public void streamedStderrCannotBecomeAStdoutEvent() throws Exception {
        var frames = new ByteArrayOutputStream();
        frame(frames, 33, "@@shrootkit stage ");
        frame(frames, 34, "@@shrootkit result ok\n");
        frame(frames, 33, "download\n" + end(23));
        frame(frames, 34, end(23));
        var events = new ByteArrayOutputStream();
        var log = new ByteArrayOutputStream();
        var result = ShellCommandOutput.read(new ByteArrayInputStream(frames.toByteArray()), MARKER,
                new ShellCommandOutput.Sink() {
                    public void write(byte[] b, int o, int n) { events.write(b, o, n); }
                    public void stderr(byte[] b, int o, int n) { log.write(b, o, n); }
                });
        assertEquals("@@shrootkit stage download\n", events.toString(StandardCharsets.UTF_8));
        assertEquals("@@shrootkit result ok\n", log.toString(StandardCharsets.UTF_8));
        assertEquals(23, result.exitCode());
    }

    @Test public void binaryStdoutAndDelayedStderrAreSeparate() throws Exception {
        final ByteArrayOutputStream frames = new ByteArrayOutputStream();
        final byte[] binary = new byte[256];
        for (int i = 0; i < 256; i++) binary[i] = (byte) i;
        frame(frames, 33, binary);
        frame(frames, 33, end(7));
        frame(frames, 34, "late diagnostic\n");
        frame(frames, 34, end(7));
        final ByteArrayOutputStream received = new ByteArrayOutputStream();
        final var result = ShellCommandOutput.read(new ByteArrayInputStream(frames.toByteArray()),
                MARKER, received::write);
        assertArrayEquals(binary, received.toByteArray());
        assertEquals("", result.output());
        assertEquals("late diagnostic\n", result.stderr());
        assertEquals(7, result.exitCode());
        assertEquals("/tmp", result.workingDirectory());
    }

    @Test public void everyByteCanBeItsOwnFrameIncludingUtf8AndMarkers() throws Exception {
        final ByteArrayOutputStream frames = new ByteArrayOutputStream();
        final String text = "one\ntwo\n\u043f\u0440\u0438\u0432\u0435\u0442\n";
        for (byte value : (text + end(0)).getBytes(StandardCharsets.UTF_8)) frame(frames, 33, new byte[]{value});
        frame(frames, 34, end(0));
        final var result = read(frames);
        assertEquals(text, result.output());
    }

    @Test public void rejectedMarkerLineAndPartialPrefixAreOrdinaryOutput() throws Exception {
        final String text = "before\036__MAGIC" + ShellCommandOutput.delimiter(MARKER) + "not-a-record\n"
                + ShellCommandOutput.delimiter(MARKER) + "interrupted";
        final ByteArrayOutputStream frames = new ByteArrayOutputStream();
        frame(frames, 33, text + end(0));
        frame(frames, 34, end(0));
        assertEquals(text, read(frames).output());
    }

    @Test public void partialPrefixesCannotGrowANeverEndingCompletion() throws Exception {
        var frames = new ByteArrayOutputStream();
        frame(frames, 33, ShellCommandOutput.delimiter(MARKER));
        for (int i = 0; i < 3; ++i) frame(frames, 33, "\036_".repeat(4096));
        var failure = assertThrows(IOException.class, () -> read(frames));
        assertEquals("shell completion too long", failure.getMessage());
    }

    @Test public void ordinaryCommandsRetainBothOutputChannels() throws Exception {
        final ByteArrayOutputStream frames = new ByteArrayOutputStream();
        frame(frames, 34, "error");
        frame(frames, 33, "out");
        frame(frames, 34, end(0));
        frame(frames, 33, end(0));
        assertEquals("errorout", read(frames).output());
    }

    @Test public void malformedOrMissingBoundariesAndFramesAreRejected() throws Exception {
        final ByteArrayOutputStream frames = new ByteArrayOutputStream();
        frame(frames, 33, end(0));
        assertThrows(IOException.class, () -> read(frames));
        frame(frames, 34, end(1));
        assertThrows(IOException.class, () -> read(frames));
        final ByteArrayOutputStream invalid = new ByteArrayOutputStream();
        frame(invalid, 98, "x");
        assertThrows(IOException.class, () -> read(invalid));
        invalid.reset();
        frame(invalid, 33, new byte[8193]);
        assertThrows(IOException.class, () -> read(invalid));
    }

    @Test public void captureIsBoundedButRedirectedStdoutIsNotTruncated() throws Exception {
        final ByteArrayOutputStream frames = new ByteArrayOutputStream();
        for (int i = 0; i < 64; i++) {
            frame(frames, 33, new byte[8192]);
            frame(frames, 34, new byte[8192]);
        }
        frame(frames, 33, end(0)); frame(frames, 34, end(0));
        final long[] count = {0};
        final var result = ShellCommandOutput.read(new ByteArrayInputStream(frames.toByteArray()), MARKER,
                (b, o, n) -> count[0] += n);
        assertEquals(524288, count[0]);
        assertTrue(result.stderrTruncated());
        assertEquals("", result.output());
        assertTrue(result.stderr().length() < 400000);
    }

    @Test public void recipientFailurePreservesObservedStderrAndStopsReading() throws Exception {
        final ByteArrayOutputStream frames = new ByteArrayOutputStream();
        frame(frames, 34, "diagnostic");
        frame(frames, 33, "content");
        final var error = assertThrows(ShellCommandOutput.Failure.class,
                () -> ShellCommandOutput.read(new ByteArrayInputStream(frames.toByteArray()), MARKER,
                        (b, o, n) -> { throw new IOException("recipient closed"); }));
        assertEquals("diagnostic", error.stderr);
        assertEquals("recipient closed", error.getMessage());
    }

    @Test public void overflowRetainsStartupAndFinalDiagnosticsAcrossRingWraps() throws Exception {
        final ByteArrayOutputStream frames = new ByteArrayOutputStream();
        final StringBuilder expected = new StringBuilder();
        for (int i = 0; i < 180; i++) {
            final String text = ("frame-" + i + ":").repeat(503);
            expected.append(text);
            frame(frames, 34, text);
        }
        expected.append("\nfatal: final diagnostic");
        frame(frames, 34, "\nfatal: final diagnostic");
        final int half = BoundedProcessRunner.DEFAULT_MAX_OUTPUT_BYTES / 2;
        final String captured = expected.substring(0, half)
                + "\n[MagicDesk: command output truncated]\n"
                + expected.substring(expected.length() - half);
        final var failure = assertThrows(ShellCommandOutput.Failure.class, () -> read(frames));
        assertTrue(failure.stderrTruncated);
        assertEquals(captured, failure.stderr);
        frame(frames, 33, end(125)); frame(frames, 34, end(125));
        final var result = read(frames);
        assertTrue(result.stderrTruncated());
        assertEquals(captured, result.stderr());
        assertEquals(captured, result.output());
        assertEquals(125, result.exitCode());
    }

    @Test public void exactCaptureLimitDoesNotTruncateOrInsertMarker() throws Exception {
        final ByteArrayOutputStream frames = new ByteArrayOutputStream();
        final byte[] block = "a".repeat(8192).getBytes(StandardCharsets.UTF_8);
        final int limit = BoundedProcessRunner.DEFAULT_MAX_OUTPUT_BYTES;
        for (int i = 0; i < limit; i += block.length) frame(frames, 34, block);
        frame(frames, 33, end(0)); frame(frames, 34, end(0));
        final var result = read(frames);
        assertFalse(result.stderrTruncated());
        assertEquals("a".repeat(limit), result.stderr());
    }

    private static ShellCommandOutput.Result read(ByteArrayOutputStream frames) throws IOException {
        return ShellCommandOutput.read(new ByteArrayInputStream(frames.toByteArray()), MARKER, null);
    }
    private static String end(int code) { return ShellCommandOutput.delimiter(MARKER) + code + "\t/tmp\n"; }
    private static void frame(ByteArrayOutputStream output, int kind, String bytes) throws IOException {
        frame(output, kind, bytes.getBytes(StandardCharsets.UTF_8));
    }
    private static void frame(ByteArrayOutputStream output, int kind, byte[] bytes) throws IOException {
        final DataOutputStream data = new DataOutputStream(output);
        data.writeByte(kind); data.writeInt(bytes.length); data.write(bytes);
    }
}
