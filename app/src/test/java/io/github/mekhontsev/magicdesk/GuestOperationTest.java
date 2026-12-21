package io.github.mekhontsev.magicdesk;

import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class GuestOperationTest {
    private static final String ID = "guest-test-operation";

    @Test public void explicitLibraryIsAnArgumentForBothCatalogTools() {
        String path = "/data/local/tmp/a ' library";
        assertEquals("'shroot' 'list'", GuestEnvironmentCatalog.shroot("", "list"));
        assertEquals("'magicdesk' 'linux' 'applications'", GuestEnvironmentCatalog.android("", "applications"));
        assertEquals(ShellCommandLine.words(java.util.List.of("shroot", "--library", path, "list")),
                GuestEnvironmentCatalog.shroot(path, "list"));
        assertEquals(ShellCommandLine.words(java.util.List.of("magicdesk", "linux", "--library", path, "dns",
                        "first", "192.0.2.1", "--replace")),
                GuestEnvironmentCatalog.android(path, "dns", "first", "192.0.2.1", "--replace"));
        assertThrows(IllegalArgumentException.class, () -> GuestEnvironmentCatalog.shroot("relative", "list"));
        assertThrows(IllegalArgumentException.class, () -> GuestEnvironmentCatalog.android("relative", "applications"));
    }

    private static GuestEnvironmentOperations.Operation operation(boolean playback, Runnable close) {
        var session = new ShellCommandSession("/", new ShellCommandSession.CommandExecutor() {
            @Override public ShellCommandOutput.Result execute(String command, ShellCommandOutput.Sink stdout) {
                throw new AssertionError("unexpected dispatch");
            }
            @Override public void close() { close.run(); }
        }, "test");
        return new GuestEnvironmentOperations.Operation(ID, "command", DesktopExecBackend.APP, 10123, playback, session);
    }

    @Test public void callerIdentityIsReservedBeforeOpeningAnotherSession() throws Exception {
        var pool = new java.util.concurrent.ScheduledThreadPoolExecutor(1) {
            @Override public void execute(Runnable worker) { /* leave receipt pending */ }
        };
        var registry = new GuestEnvironmentOperations(pool);
        try {
            var receipt = registry.submit(ID, key -> operation(false, () -> { }), null);
            assertEquals(ID, receipt.getString("operationId"));
            var first = registry.require(ID);
            assertEquals(receipt.getString("instanceId"), first.snapshot().getString("instanceId"));
            for (String id : new String[]{ID, "short", "not/a/valid-operation"}) {
                assertThrows(IllegalArgumentException.class, () -> registry.submit(id,
                        key -> { throw new AssertionError("opened a second session"); }, null));
            }
            first.finish();
            assertThrows(IllegalArgumentException.class, () -> registry.submit(ID,
                    key -> { throw new AssertionError("replayed completed command"); }, null));
            assertSame(first, registry.require(ID));
        } finally { pool.shutdownNow(); }
    }

    @Test public void rejectedWorkerNeverConsumesCapacityAndPreservesCleanupFailures() {
        var rejected = new java.util.concurrent.RejectedExecutionException("worker unavailable");
        var closed = new java.util.ArrayList<String>();
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor(r -> { throw rejected; });
        var registry = new GuestEnvironmentOperations(pool);
        try {
            for (int i = 0; i < 6; i++) {
                var cleanup = new IllegalStateException("command cleanup " + i);
                var operation = operation(true, () -> { closed.add("command"); throw cleanup; });
                operation.audioSlot.attach(() -> closed.add("audio"));
                assertSame(rejected, assertThrows(java.util.concurrent.RejectedExecutionException.class,
                        () -> registry.submit(ID, key -> operation, null)));
                assertSame(cleanup, rejected.getSuppressed()[i]);
                assertEquals(java.util.List.of("command", "audio"), closed);
                closed.clear();
                assertThrows(java.io.IOException.class, () -> registry.require(operation.id));
            }
        } finally { pool.shutdownNow(); }
    }

    @Test public void cleanupFailureDoesNotStrandCompletionOrTheAudioService() throws Exception {
        var events = new java.util.ArrayList<String>();
        var op = operation(true, () -> { events.add("command"); throw new IllegalStateException("close refused"); });
        op.audioSlot.attach(() -> events.add("audio"));
        op.exitCode = 0;
        op.finish();
        var result = op.observe(0, 0);
        assertEquals("failed", result.getString("state"));
        assertEquals(0, result.getInt("exitCode"));
        assertEquals("close refused", result.getString("error"));
        op.cancel();
        assertEquals(java.util.List.of("command", "audio"), events);
    }

    @Test public void wrappedTailPreservesLatestBytesAcrossSmallAndOversizeWrites() throws Exception {
        var op = operation(false, () -> { });
        var input = new java.io.ByteArrayOutputStream();
        var random = new java.util.Random(9192);
        for (int length : new int[]{0, 1, 65534, 1, 2, 19, 65535, 7, 90000, 1, 0}) {
            byte[] block = new byte[length + 4]; random.nextBytes(block);
            input.write(block, 3, length);
            op.append(block, 3, length);
            byte[] all = input.toByteArray();
            int start = Math.max(0, all.length - 65536);
            var result = op.snapshot();
            assertEquals(new String(all, start, all.length - start, StandardCharsets.UTF_8), result.getString("output"));
            assertEquals(all.length, result.getLong("outputBytes"));
            assertEquals(start > 0, result.getBoolean("truncated"));
        }
        op.cancel();
        long revision = op.snapshot().getLong("revision");
        op.cancel();
        assertEquals(revision, op.snapshot().getLong("revision"));
    }

    @Test public void outputIsBoundedAndCancellationDoesNotClaimCompletion() throws Exception {
        var operation = new GuestEnvironmentOperations.Operation(ID, "literal command", DesktopExecBackend.APP, 10123, false,
                new ShellCommandSession("/data/user/0/test"));
        byte[] bytes = "x".repeat(70000).getBytes(StandardCharsets.UTF_8);
        operation.append(bytes, 0, bytes.length);
        var running = operation.snapshot();
        assertEquals("app", running.getString("backend"));
        assertEquals(10123, running.getInt("executorUid"));
        assertEquals(65536, running.getString("output").length());
        assertEquals(70000, running.getLong("outputBytes"));
        assertTrue(running.getBoolean("truncated"));
        operation.cancel();
        var cancelled = operation.observe(-1, 0);
        assertTrue(cancelled.getBoolean("cancelRequested"));
        assertEquals("running", cancelled.getString("state"));
        assertTrue(cancelled.isNull("exitCode"));
        assertFalse(cancelled.getBoolean("safeToRetry"));
        operation.done = true;
        assertEquals("cancelled", operation.snapshot().getString("state"));
        operation.exitCode = 0;
        assertEquals("completed", operation.snapshot().getString("state"));
    }
}
