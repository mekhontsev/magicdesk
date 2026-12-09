package io.github.mekhontsev.magicdesk;

import java.util.List;

/** Adapter from the existing Desktop publication and action gateway, without its own observer. */
final class DesktopShellTasks implements AutoCloseable {
    private final DesktopShellActivity host;
    final ShellTaskCatalog catalog = new ShellTaskCatalog(this::request);

    DesktopShellTasks(DesktopShellActivity host) { this.host = host; }

    void update(TaskRepository.Snapshot snapshot) {
        if (snapshot == null || !snapshot.available) { catalog.update(List.of(), false); return; }
        // Every window Desktop controls, as its window commands do: the title strip must be able
        // to carry the controls of any window that drops Android's caption.
        catalog.update(snapshot.tasks.stream().filter(DesktopManagedTaskPolicy::isControllableApplicationTask).map(task -> {
            var app = LauncherAppRepository.findApplication(host.getLauncherApps(), host.appProfile().application(task));
            // A captionless window, framed or not, has its controls in the strip.
            return new ShellTaskCatalog.Task(task.taskId, identity(task),
                    bounded(TaskTitle.resolve(host, app, task), 512), task.packageName, task.active, task.isFullscreen(), maximized(task),
                    MagicDeskRuntime.isTaskConcealed(host.getCurrentDisplayId(), task.taskId), task.isCaptionlessWindow(),
                    task.frameTaskId, task.frameGeometry());
        }).toList(), true);
    }

    /** A published task, or null when it is unknown. */
    TaskRepository.TaskEntry task(int taskId) {
        var tasks = host.getTaskSnapshot();
        if (tasks == null || !tasks.available) return null;
        for (var task : tasks.tasks) {
            if (task.taskId == taskId) return task;
        }
        return null;
    }

    /**
     * The application of a published task as the taskbar presents it, including MagicDesk's own
     * tools, or null when it is unknown.
     */
    AppItem application(int taskId) {
        var task = task(taskId);
        return task == null ? null : host.findOrLoadApp(host.getLauncherApps(), task);
    }

    private static String identity(TaskRepository.TaskEntry task) {
        return task.userId + ":" + task.packageName + ":" + task.componentName;
    }

    private static String bounded(String value, int size) {
        return BoundedText.prefix(value, size);
    }

    private boolean maximized(TaskRepository.TaskEntry task) {
        var layout = host.panels().shellScope().snapshot();
        if (!task.isDesktopWindow() || layout == null) return false;
        var work = layout.workArea();
        return task.bounds.equals(new android.graphics.Rect(work.left(), work.top(), work.right(), work.bottom()));
    }

    private void request(ShellTaskCatalog.Task target, ShellTaskCatalog.Action action) {
        var tasks = host.getTaskSnapshot();
        if (tasks == null || !tasks.available) return;
        var task = DesktopShellActivity.findTask(tasks, target.taskId());
        int display = host.getCurrentDisplayId();
        if (task == null || task.displayId != display || !identity(task).equals(target.identity())
                || !DesktopRuntimeBridge.hasWorkspace(display)) return;
        host.panels().releaseShellKeyboard();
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
            case BACK -> host.backToTask(task);
        }
    }

    @Override public void close() { catalog.close(); }
}
