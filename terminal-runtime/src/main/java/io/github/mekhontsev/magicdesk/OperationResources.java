package io.github.mekhontsev.magicdesk;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Reserves ownership before asynchronous startup; completion and cancellation may arrive first. */
public final class OperationResources implements Closeable {
    private final List<Slot> slots = new ArrayList<>();
    private boolean closed;

    public synchronized boolean isClosed() { return closed; }

    public synchronized Slot reserve() {
        Slot slot = new Slot();
        slot.done = closed;
        if (!closed) slots.add(slot);
        return slot;
    }

    @Override public void close() {
        List<Slot> owned;
        synchronized (this) {
            if (closed) return;
            closed = true;
            owned = new ArrayList<>(slots);
            slots.clear();
        }
        RuntimeException failure = null;
        for (int i = owned.size() - 1; i >= 0; i--) {
            try { owned.get(i).close(); }
            catch (RuntimeException error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }

    public final class Slot implements Closeable {
        private boolean done;
        private Closeable resource;

        public void attach(Closeable value) {
            synchronized (OperationResources.this) {
                if (!done) { resource = value; return; }
            }
            release(value);
        }

        @Override public void close() {
            Closeable value;
            synchronized (OperationResources.this) {
                if (done) return;
                done = true;
                slots.remove(this);
                value = resource;
                resource = null;
            }
            release(value);
        }
    }

    private static void release(Closeable value) {
        if (value != null) try { value.close(); } catch (IOException ignored) { }
    }
}
