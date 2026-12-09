package io.github.mekhontsev.magicdesk;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Workspace-scoped public handles; stale protocol requests never become raw task operations. */
final class ShellTaskCatalog implements AutoCloseable {
    enum Action { ACTIVATE, MAXIMIZE, FULLSCREEN, UNMAXIMIZE, UNFULLSCREEN, CLOSE, MINIMIZE, UNMINIMIZE, BACK }
    /**
     * {@code captionless}: a maximized window without a title bar of its own, whose controls
     * Desktop's title strip draws. {@code frameTaskId} and {@code frame}: the frame task and frame
     * of a window that MagicDesk frames, or -1 and null.
     */
    record Task(int taskId, String identity, String title, String appId, boolean active, boolean fullscreen, boolean maximized, boolean minimized,
            boolean captionless, int frameTaskId, WindowFrameGeometry frame) {
        Task(int taskId, String identity, String title, String appId, boolean active, boolean fullscreen, boolean maximized,
                boolean minimized, boolean captionless) {
            this(taskId, identity, title, appId, active, fullscreen, maximized, minimized, captionless, -1, null);
        }
    }
    record Window(long id, Task task) { }
    interface Actions { void request(Task task, Action action); }
    private final Actions actions;
    private Map<Integer, Window> windows = Map.of();
    private final ShellChangeListeners listeners = new ShellChangeListeners();
    private List<Window> snapshot = List.of();
    private long serial;
    private boolean available, closed;

    ShellTaskCatalog(Actions actions) { this.actions = java.util.Objects.requireNonNull(actions); }
    List<Window> snapshot() { return snapshot; }
    boolean available() { return available && !closed; }
    boolean closed() { return closed; }
    void listen(Runnable listener) { if (closed) throw new IllegalStateException("Workspace closed"); listeners.add(listener); }
    void unlisten(Runnable listener) { listeners.remove(listener); }

    void update(List<Task> tasks, boolean known) {
        if (closed) return;
        boolean availabilityChanged = available != known;
        if (!known) {
            available = false;
            if (availabilityChanged) listeners.publish();
            return;
        }
        var next = new LinkedHashMap<Integer, Window>();
        long nextSerial = serial;
        for (var task : tasks) {
            if (next.containsKey(task.taskId())) throw new IllegalArgumentException("Duplicate task identity");
            var previous = windows.get(task.taskId());
            long id = previous != null && previous.task().identity().equals(task.identity()) ? previous.id() : ++nextSerial;
            next.put(task.taskId(), new Window(id, task));
        }
        var publication = List.copyOf(next.values());
        if (snapshot.equals(publication) && !availabilityChanged) return;
        serial = nextSerial;
        windows = next;
        snapshot = publication;
        available = true;
        listeners.publish();
    }

    boolean request(long id, Action action) {
        if (closed || !available) return false;
        for (var window : snapshot) if (window.id() == id) {
            actions.request(window.task(), java.util.Objects.requireNonNull(action));
            return true;
        }
        return false;
    }

    @Override public void close() {
        if (closed) return;
        closed = true; available = false;
        windows = Map.of(); snapshot = List.of();
        listeners.publishClosure();
    }
}
