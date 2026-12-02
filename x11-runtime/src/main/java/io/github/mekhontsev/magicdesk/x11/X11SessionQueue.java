package io.github.mekhontsev.magicdesk.x11;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Serializes renderer commands and owns the acknowledgement of native teardown. */
final class X11SessionQueue implements AutoCloseable {
    private final BooleanSupplier onOwner;
    private final Predicate<Runnable> enqueue;
    private final Runnable destroy;
    private FutureTask<Void> shutdown;

    X11SessionQueue(BooleanSupplier onOwner, Predicate<Runnable> enqueue, Runnable destroy) {
        this.onOwner = onOwner;
        this.enqueue = enqueue;
        this.destroy = destroy;
    }

    synchronized void post(Runnable action) {
        if (shutdown == null) enqueue.test(action);
    }

    <T> T dispatch(Callable<T> action, boolean optional) {
        boolean owner = onOwner.getAsBoolean();
        FutureTask<T> task;
        FutureTask<Void> closing;
        synchronized (this) {
            closing = shutdown;
            if (closing != null) {
                if (!optional) throw new IllegalStateException("X11 session is closed");
                task = null;
            } else {
                task = new FutureTask<>(action);
                if (!owner) enqueue(task);
            }
        }
        if (task == null) {
            if (!owner) await(closing);
            return null;
        }
        if (owner) task.run();
        return await(task);
    }

    private void enqueue(Runnable task) {
        if (!enqueue.test(task)) throw new IllegalStateException("X11 session stopped");
    }

    @Override public void close() {
        FutureTask<Void> task;
        synchronized (this) {
            if (shutdown == null) {
                // Teardown follows every accepted command, including the current native callback.
                var end = new FutureTask<Void>(destroy, null);
                enqueue(end);
                shutdown = end;
            }
            task = shutdown;
        }
        if (!onOwner.getAsBoolean()) await(task);
    }

    private static <T> T await(FutureTask<T> task) {
        boolean interrupted = false;
        try {
            // The submitted operation keeps borrowed resources until acknowledgement.
            for (;;) {
                try { return task.get(); }
                catch (InterruptedException error) { interrupted = true; }
            }
        } catch (ExecutionException error) {
            throw new IllegalStateException("X11 operation failed", error.getCause());
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
