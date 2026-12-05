package io.github.mekhontsev.magicdesk;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayDeque;

/** Reserves ownership before asynchronous startup; completion and cancellation may arrive first. */
public final class OperationResources implements Closeable {
    private ArrayDeque<Slot> slots = new ArrayDeque<>();

    public synchronized boolean isClosed() { return slots == null; }

    public synchronized Slot reserve() {
        Slot slot = new Slot();
        slot.done = slots == null;
        if (slots != null) slots.addFirst(slot);
        return slot;
    }

    @Override public void close() {
        ArrayDeque<Slot> owned;
        synchronized (this) {
            if (slots == null) return;
            owned = slots;
            slots = null;
        }
        ResourceCleanup.all(owned, Slot::close, null);
    }

    public final class Slot implements Closeable {
        private boolean done;
        private Closeable resource;

        public void attach(Closeable value) {
            synchronized (OperationResources.this) {
                if (!done && slots != null) { resource = value; return; }
            }
            release(value);
        }

        @Override public void close() {
            Closeable value;
            synchronized (OperationResources.this) {
                if (done) return;
                done = true;
                if (slots != null) slots.remove(this);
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
