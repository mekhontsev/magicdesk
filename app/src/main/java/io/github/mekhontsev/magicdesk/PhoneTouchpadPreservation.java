package io.github.mekhontsev.magicdesk;

import java.io.Closeable;
import java.io.IOException;
import java.util.function.IntSupplier;

/** One observer's overlapping launch scopes share a single Shell task identity. */
final class PhoneTouchpadPreservation {
    interface Sink { void setTask(int taskId) throws IOException; }

    private final IntSupplier requestedTask;
    private final Sink sink;
    private int scopes;
    private long generation;
    private int published = -1;

    PhoneTouchpadPreservation(IntSupplier requestedTask, Sink sink) {
        this.requestedTask = requestedTask;
        this.sink = sink;
    }

    synchronized Closeable acquire() throws IOException {
        try {
            publish(requestedTask.getAsInt());
        } catch (IOException failure) {
            // A lost acknowledgement may still have armed Shell without a scope.
            if (scopes == 0) {
                try { publish(-1); }
                catch (IOException cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
            }
            throw failure;
        }
        scopes++;
        final long owner = generation;
        return new Closeable() {
            private boolean closed;

            @Override public void close() throws IOException {
                synchronized (PhoneTouchpadPreservation.this) {
                    if (closed || owner != generation) return;
                    closed = true;
                    if (--scopes == 0) publish(-1);
                }
            }
        };
    }

    synchronized void refresh() throws IOException {
        publish(scopes == 0 ? -1 : requestedTask.getAsInt());
    }

    synchronized void reset() throws IOException {
        scopes = 0;
        generation++;
        publish(-1);
    }

    private void publish(int taskId) throws IOException {
        if (published == taskId) return;
        published = Integer.MIN_VALUE;
        sink.setTask(taskId);
        published = taskId;
    }
}
