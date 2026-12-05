package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Event-thread invalidations of committed shell state, including reentrant replacement. */
final class ShellChangeListeners {
    private static final class Registration {
        Runnable listener;
        Registration(Runnable listener) { this.listener = listener; }
    }

    private final List<Registration> live = new ArrayList<>();
    private Registration[] snapshot;
    private long generation;

    void add(Runnable listener) {
        Objects.requireNonNull(listener);
        for (var slot : live) if (listener.equals(slot.listener)) return;
        live.add(new Registration(listener));
        snapshot = null;
    }

    void remove(Runnable listener) {
        for (int i = 0; i < live.size(); i++) {
            if (!Objects.equals(live.get(i).listener, listener)) continue;
            live.remove(i).listener = null;
            snapshot = null;
            return;
        }
    }

    void publish() {
        long current = ++generation;
        if (live.isEmpty()) return;
        if (snapshot == null) snapshot = live.toArray(new Registration[0]);
        Throwable failure = null;
        for (var slot : snapshot) {
            if (current != generation) break;
            if (slot.listener == null) continue;
            try { slot.listener.run(); }
            catch (RuntimeException | Error error) { failure = ResourceCleanup.combine(failure, error); }
        }
        ResourceCleanup.rethrowUnchecked(failure);
    }

    void publishClosure() {
        try { publish(); }
        finally { live.clear(); snapshot = null; }
    }
}
