package io.github.mekhontsev.magicdesk;

import java.io.Closeable;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One listener's finite handshake capacity; a partial peer never occupies the Binder thread. */
final class LinuxSocketAdmissions implements Closeable {
    private final ThreadPoolExecutor workers;

    LinuxSocketAdmissions(String name) {
        workers = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(2), task -> new Thread(task, name));
        workers.allowCoreThreadTimeOut(true);
    }

    boolean offer(Runnable handshake) {
        try { workers.execute(handshake); return true; }
        catch (RejectedExecutionException unavailable) { return false; }
    }

    @Override public void close() {
        // The owner cancels its sockets. Already offered tasks retain their own cleanup obligations.
        workers.shutdown();
    }
}
