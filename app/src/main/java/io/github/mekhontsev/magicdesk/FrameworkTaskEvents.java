package io.github.mekhontsev.magicdesk;

import android.app.TaskStackListener;
import android.content.ComponentName;
import android.os.Handler;
import java.io.Closeable;
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Event-only task ownership for shared work; does not start Desktop's sampler. */
final class FrameworkTaskEvents {
    private FrameworkTaskEvents() { }

    static Closeable observeApplicationUids(int displayId, Handler handler,
            Consumer<Set<Integer>> consumer,
            Consumer<Exception> failure) throws ReflectiveOperationException {
        final Object service = HiddenTaskApi.getService();
        return observeChanges(service, handler, () ->
                consumer.accept(FrameworkTaskSnapshotSource.readApplicationUids(service, displayId)), failure);
    }

    interface Sample { void read() throws ReflectiveOperationException; }

    static Closeable observeChanges(Object service, Handler handler, Sample read,
            Consumer<Exception> failure) throws ReflectiveOperationException {
        final AtomicBoolean closed = new AtomicBoolean();
        final Runnable sample = () -> {
            if (closed.get()) return;
            try { read.read(); }
            catch (ReflectiveOperationException | RuntimeException error) { failure.accept(error); }
        };
        final TaskStackListener listener = new TaskStackListener() {
            private void changed() {
                if (closed.get()) return;
                handler.removeCallbacks(sample);
                handler.post(sample);
            }
            @Override public void onTaskStackChanged() { changed(); }
            @Override public void onTaskCreated(int taskId, ComponentName component) { changed(); }
            @Override public void onTaskRemoved(int taskId) { changed(); }
            @Override public void onTaskDisplayChanged(int taskId, int newDisplayId) { changed(); }
        };
        HiddenTaskApi.registerTaskStackListener(service, listener);
        try { read.read(); }
        catch (ReflectiveOperationException | RuntimeException error) {
            closed.set(true);
            handler.removeCallbacks(sample);
            try { HiddenTaskApi.unregisterTaskStackListener(service, listener); }
            catch (ReflectiveOperationException | RuntimeException cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
        return () -> {
            if (!closed.compareAndSet(false, true)) return;
            handler.removeCallbacks(sample);
            try { HiddenTaskApi.unregisterTaskStackListener(service, listener); }
            catch (ReflectiveOperationException error) { throw new IOException(error); }
        };
    }
}
