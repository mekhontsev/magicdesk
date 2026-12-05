package io.github.mekhontsev.magicdesk;

import java.util.Set;

/** Event-thread presentation policy for one workspace, independent of geometry and protocol. */
final class ShellPresentationScope implements AutoCloseable {
    private Set<ShellSurface.Layer> visible = Set.of(ShellSurface.Layer.values());
    private final ShellChangeListeners listeners = new ShellChangeListeners();
    private boolean closed;

    boolean visible(ShellSurface.Layer layer) { return visible.contains(layer); }
    boolean isClosed() { return closed; }

    void update(Set<ShellSurface.Layer> layers) {
        if (closed) throw new IllegalStateException("Shell presentation scope is closed");
        if (visible.equals(layers)) return;
        visible = Set.copyOf(layers);
        listeners.publish();
    }

    void listen(Runnable listener) {
        if (closed) throw new IllegalStateException("Shell presentation scope is closed");
        listeners.add(listener);
    }

    void unlisten(Runnable listener) { listeners.remove(listener); }

    @Override public void close() {
        if (closed) return;
        closed = true;
        visible = Set.of();
        listeners.publishClosure();
    }
}
