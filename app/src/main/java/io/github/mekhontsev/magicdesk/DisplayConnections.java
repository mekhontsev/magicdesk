package io.github.mekhontsev.magicdesk;

import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Main-thread subscriptions to one lifetime of an Android display. */
final class DisplayConnections implements DisplayManager.DisplayListener {
    private static DisplayConnections current;
    private final DisplayManager manager = MagicDeskApplication.applicationContext().getSystemService(DisplayManager.class);
    private final Map<Integer, Set<Watch>> watches = new HashMap<>();

    static final class Watch implements AutoCloseable {
        private final int id;
        private final Runnable changed;
        private Runnable removed;

        private Watch(int id, Runnable removed, Runnable changed) {
            this.id = id;
            this.removed = removed;
            this.changed = changed;
        }

        // A task configuration can arrive before the display-removal callback.
        boolean connected() {
            Display display = removed == null || current == null ? null : current.manager.getDisplay(id);
            return display != null && display.isValid();
        }

        @Override public void close() {
            if (removed == null) return;
            removed = null;
            if (current == null) return;
            var group = current.watches.get(id);
            if (group != null && group.remove(this) && group.isEmpty()) {
                current.watches.remove(id);
                current.unregisterIfIdle();
            }
        }
    }

    static Watch watch(int id, Runnable removed) {
        return watch(id, removed, null);
    }

    // A Shell-owned source may not be visible in the public inventory. Only
    // an Activity following its own display needs to verify public visibility.
    static Watch watch(int id, Runnable removed, Runnable changed) {
        if (current == null) {
            var next = new DisplayConnections();
            next.manager.registerDisplayListener(next, new Handler(Looper.getMainLooper()));
            current = next;
        }
        var watch = new Watch(id, removed, changed);
        current.watches.computeIfAbsent(id, unused -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(watch);
        return watch;
    }

    private void unregisterIfIdle() {
        if (!watches.isEmpty()) return;
        current = null;
        manager.unregisterDisplayListener(this);
    }

    @Override public void onDisplayChanged(int id) {
        var group = watches.get(id);
        if (group == null) return;
        for (var watch : group)
            if (watch.removed != null && watch.changed != null) watch.changed.run();
    }
    @Override public void onDisplayAdded(int id) { onDisplayRemoved(id); }
    @Override public void onDisplayRemoved(int id) {
        if (current != this) return;
        // Unlink the entire generation before callbacks can subscribe to a reused ID.
        var previous = watches.remove(id);
        if (previous == null) return;
        unregisterIfIdle();
        for (var watch : previous) {
            var removed = watch.removed;
            watch.removed = null;
            if (removed != null) removed.run();
        }
    }
}
