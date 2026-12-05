package io.github.mekhontsev.magicdesk;

import android.os.Binder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class FileServiceShutdownChecks {
    static void verify(Path parent) throws Exception {
        Path dir = Files.createTempDirectory(parent, "file-queue-");
        var workers = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var completions = new CountDownLatch(4);
        Set<Long> cancelled = ConcurrentHashMap.newKeySet();
        var failingCallback = new java.util.concurrent.atomic.AtomicLong(-1);
        class Events {
            void block() {
                workers.countDown();
                // EVENT_WAIT: release or worker interruption on service close; expiry fails the fixture.
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Worker not closed");
                } catch (InterruptedException expected) { Thread.currentThread().interrupt(); }
            }
            void finish(long id, boolean success) {
                if (!success) cancelled.add(id);
                completions.countDown();
            }
        }
        Events events = new Events();
        var operations = new IFileOperationCallback.Stub() {
            @Override public void onProgress(long id, int done, int total, String name, long bytes) { events.block(); }
            @Override public void onFinished(long id, boolean success, String msg) {
                events.finish(id, success);
                if (id == failingCallback.get()) throw new IllegalStateException("local client gone");
            }
        };
        var searches = new IFileSearchCallback.Stub() {
            @Override public void onBatch(long id, ShellFileInfo[] batch) { events.block(); }
            @Override public void onFinished(long id, boolean success, boolean truncated, String msg) { events.finish(id, success); }
        };
        try (var files = new ShellFileSystem()) {
            var owner = new Binder();
            var sources = new String[]{Files.write(dir.resolve("item.txt"), new byte[]{1}).toString()};
            var destination = Files.createDirectory(dir.resolve("out")).toString();
            long op = files.startOperation(ShellFileSystem.OPERATION_COPY, sources, destination, operations, owner);
            long search = files.startSearch(dir.toString(), "item", false, 1, searches, owner);
            // EVENT_WAIT: both workers enter their first callbacks; expiry means the queue was not exercised.
            if (!workers.await(10, TimeUnit.SECONDS)) throw new AssertionError("Workers did not start");
            long queuedOp = files.startOperation(ShellFileSystem.OPERATION_COPY, sources, destination, operations, owner);
            long queuedSearch = files.startSearch(dir.toString(), "item", false, 1, searches, owner);
            failingCallback.set(queuedOp);
            files.close();
            release.countDown();
            // EVENT_WAIT: every accepted ID gets a terminal result, including work never dispatched.
            if (!completions.await(10, TimeUnit.SECONDS)
                    || !cancelled.equals(Set.of(op, search, queuedOp, queuedSearch)))
                throw new AssertionError("Incomplete cancellation: " + cancelled);
            if (Files.exists(Path.of(destination, "item.txt"))) throw new AssertionError("Cancelled copy executed");
        } finally {
            release.countDown();
            FileTreeDeletion.deleteIfExists(dir);
        }
    }

    private FileServiceShutdownChecks() {}
}
