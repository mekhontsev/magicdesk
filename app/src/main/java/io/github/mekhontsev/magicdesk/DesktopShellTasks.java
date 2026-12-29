package io.github.mekhontsev.magicdesk;

import java.util.List;

/** Adapter from the existing Desktop publication and action gateway, without its own observer. */
final class DesktopShellTasks implements AutoCloseable {
    private final DesktopShellActivity host;
    final ShellTaskCatalog catalog = new ShellTaskCatalog(this::request);

    DesktopShellTasks(DesktopShellActivity host) { this.host = host; }

    void update(TaskRepository.Snapshot snapshot) {
        if (snapshot == null || !snapshot.available) { catalog.update(List.of(), false); return; }
        catalog.update(snapshot.tasks.stream().filter(host::isTaskbarTask).map(task -> {
            var app = LauncherAppRepository.findApplication(host.getLauncherApps(), host.appProfile().application(task));
            return new ShellTaskCatalog.Task(task.taskId, identity(task),
                    bounded(TaskTitle.resolve(host, app, task), 512), task.packageName, task.active, task.isFullscreen(), maximized(task),
                    host.composedWindows() != null ? !task.visible
                            : MagicDeskRuntime.isTaskConcealed(host.getCurrentDisplayId(), task.taskId));
        }).toList(), true);
    }

    private static String identity(TaskRepository.TaskEntry task) {
        return task.userId + ":" + task.packageName + ":" + task.componentName;
    }

    private static String bounded(String value, int size) {
        return BoundedText.prefix(value, size);
    }

    private boolean maximized(TaskRepository.TaskEntry task) {
        if (host.composedWindows() != null) {
            var window = host.composedWindows().find(task);
            return window != null && window.arrangement() == DesktopWindowAction.MAXIMIZE;
        }
        var layout = host.panels().shellScope().snapshot();
        if (!task.isFreeform() || layout == null) return false;
        var work = layout.workArea();
        return task.bounds.equals(new android.graphics.Rect(work.left(), work.top(), work.right(), work.bottom()));
    }

    private void request(ShellTaskCatalog.Task target, ShellTaskCatalog.Action action) {
        var tasks = host.getTaskSnapshot();
        if (tasks == null || !tasks.available) return;
        var task = DesktopShellActivity.findTask(tasks, target.taskId());
        int display = host.getCurrentDisplayId();
        if (task == null || task.displayId != display || !identity(task).equals(target.identity())
                || !DesktopEngine.has(display)) return;
        host.panels().releaseShellKeyboard();
        if (host.composedWindows() != null) {
            host.composedWindows().request(task, action);
            return;
        }
        TaskRepository.ActionCallback completed = result -> {
            if (result == null || !result.success) CompatibilityDiagnostics.record("SHELL-ACTION-001",
                    "External panel action failed", action + ": " + (result == null ? "missing result" : result.message));
        };
        switch (action) {
            case ACTIVATE -> MagicDeskRuntime.focusDesktopTask(display, task.taskId, completed);
            case MINIMIZE -> MagicDeskRuntime.concealTask(display, task.taskId, completed);
            case UNMINIMIZE -> {
                if (MagicDeskRuntime.isTaskConcealed(display, task.taskId))
                    MagicDeskRuntime.focusDesktopTask(display, task.taskId, completed);
            }
            case CLOSE -> MagicDeskRuntime.closeTask(task, completed);
            case MAXIMIZE -> MagicDeskRuntime.setMaximized(display, task.taskId,
                    io.github.mekhontsev.magicdesk.hosted.HostedMaximization.BOTH, completed);
            case FULLSCREEN -> { if (!task.isFullscreen()) MagicDeskRuntime.makeTaskFullscreen(task, completed); }
            case UNMAXIMIZE -> MagicDeskRuntime.setMaximized(display, task.taskId,
                    io.github.mekhontsev.magicdesk.hosted.HostedMaximization.NONE, completed);
            case UNFULLSCREEN -> { if (task.isFullscreen()) MagicDeskRuntime.arrangeTask(display, task.taskId, DesktopWindowAction.RESTORE); }
        }
    }

    @Override public void close() { catalog.close(); }
}
