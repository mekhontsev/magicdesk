package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public final class HostedServerProcessTest {
    @Test public void failedSetupRemovesOnlyItsOwnDirectory() throws Exception {
        var parent = Files.createTempDirectory("hosted-setup");
        var directory = parent.resolve("session");
        var failure = new AssertionError("failed setup");
        HostedServerProcess.Setup setup = () -> { Files.writeString(directory.resolve("partial"), "test"); throw failure; };
        CommandExecution.Completion completion = (code, output, error) -> fail("completion before launch");
        try {
            assertSame(failure, assertThrows(AssertionError.class, () ->
                    HostedServerProcess.start(List.of("sh"), Map.of(), directory, "setup", setup, completion)));
            assertFalse(Files.exists(directory));
            Files.createDirectory(directory);
            Files.writeString(directory.resolve("other"), "keep");
            assertThrows(java.nio.file.FileAlreadyExistsException.class, () ->
                    HostedServerProcess.start(List.of("sh"), Map.of(), directory, "setup", setup, completion));
            assertEquals("keep", Files.readString(directory.resolve("other")));
        } finally { FileTreeDeletion.deleteIfExists(parent); }
    }

    @Test public void refusedReaderTerminatesChildWithoutReportingSpontaneousExit() throws Exception {
        var directory = Files.createTempDirectory("hosted-admission");
        var process = new ProcessBuilder("sh", "-c", "exec sleep 120").start();
        try {
            var expected = new IllegalStateException("worker refused");
            assertSame(expected, assertThrows(IllegalStateException.class, () ->
                    HostedServerProcess.monitor(process, directory, task -> { throw expected; },
                            (code, text, error) -> fail("completion after refused startup"))));
            assertTrue("child survived failed launch", process.waitFor(5, TimeUnit.SECONDS));
        } finally { process.destroyForcibly(); FileTreeDeletion.deleteIfExists(directory); }
    }

    @Test public void failedServerReportsBothEndsOfItsLogAfterDirectoryCleanup() throws Exception {
        var parent = Files.createTempDirectory("hosted-server");
        var directory = parent.resolve("session");
        var result = new CompletableFuture<String>();
        try {
            String prefix = "startup: " + "a".repeat(8192 - 9);
            String suffix = "b".repeat(8192 - 6) + ": exit";
            String log = prefix + "omitted".repeat(2000) + suffix;
            try (var server = HostedServerProcess.start(List.of("sh", "-c", "printf %s \"$1\"; exit 9", "sh", log),
                    Map.of(), directory, "test-hosted-log", () -> Files.writeString(directory.resolve("owned"), "session"),
                    (code, text, failure) -> {
                        try {
                            assertNull(failure);
                            assertEquals(9, code);
                            assertTrue("startup diagnostics lost", text.startsWith(prefix));
                            assertTrue("exit diagnostics lost", text.endsWith(suffix));
                            assertFalse("stale directory visible to completion", Files.exists(directory));
                            result.complete(text);
                        } catch (Throwable error) { result.completeExceptionally(error); }
                    })) {
                assertFalse(result.get(10, TimeUnit.SECONDS).contains("omitted"));
            }
        } finally { FileTreeDeletion.deleteIfExists(parent); }
    }

    @Test public void failedReadAndTerminationStillCleanAndComplete() throws Exception {
        var directory = Files.createTempDirectory("hosted-read-failed");
        var read = new IllegalStateException("cannot open log");
        var stop = new IllegalStateException("cannot stop");
        var process = new Process() {
            @Override public java.io.OutputStream getOutputStream() { return java.io.OutputStream.nullOutputStream(); }
            @Override public java.io.InputStream getInputStream() { throw read; }
            @Override public java.io.InputStream getErrorStream() { throw new AssertionError(); }
            @Override public int waitFor() { throw new AssertionError(); }
            @Override public int exitValue() { throw new IllegalThreadStateException(); }
            @Override public void destroy() { throw stop; }
        };
        var result = new CompletableFuture<Throwable>();
        try (var ignored = HostedServerProcess.monitor(process, directory, task -> {
            Thread worker = new Thread(task);
            worker.setUncaughtExceptionHandler((thread, error) -> result.completeExceptionally(error));
            return worker;
        }, (code, text, error) -> {
            assertFalse(Files.exists(directory));
            assertEquals(-1, code);
            assertTrue(result.complete(error));
        })) {
            assertSame(read, result.get(5, TimeUnit.SECONDS));
            assertArrayEquals(new Throwable[]{stop}, read.getSuppressed());
        } finally { FileTreeDeletion.deleteIfExists(directory); }
    }
}
