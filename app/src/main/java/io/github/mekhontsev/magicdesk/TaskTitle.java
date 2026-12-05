package io.github.mekhontsev.magicdesk;

import android.content.Context;

/** Shared task label for overview and application pickers. */
final class TaskTitle {
    private TaskTitle() { }

    record Labels(String title, String detail) {}

    static boolean localWindow(Context context, TaskRepository.TaskEntry task) {
        return task.taskId >= 0 && BuildConfig.APPLICATION_ID.equals(task.packageName)
                && AppProfile.current(context).owns(task.userId);
    }

    static String resolve(Context context, AppItem app, TaskRepository.TaskEntry task) {
        if (!localWindow(context, task)) return fallback(context, app, task);
        return localLabels(context, app, task, false).title();
    }

    static Labels describe(Context context, AppItem app, TaskRepository.TaskEntry task) {
        return localWindow(context, task) ? localLabels(context, app, task, true)
                : new Labels(fallback(context, app, task), "");
    }

    private static Labels localLabels(Context context, AppItem app, TaskRepository.TaskEntry task, boolean detail) {
        var presentation = BuiltInWindowRegistry.presentation(task);
        var viewer = detail ? DisplayPresentations.forTask(task.taskId) : null;
        var terminal = presentation == null || (detail && viewer == null)
                ? ConsoleTerminalRegistry.snapshotForTask(task.taskId) : null;
        String title = presentation != null ? presentation.title() : terminal != null ? terminal.taskLabel(context)
                : fallback(context, app, task);
        var source = viewer == null ? null : viewer.source;
        String subtitle = source != null ? context.getString(R.string.independent_viewer_source, source.name, source.id)
                : detail && terminal != null ? terminal.workingDirectory : "";
        return new Labels(title, subtitle);
    }

    private static String fallback(Context context, AppItem app, TaskRepository.TaskEntry task) {
        var entry = BuiltInDesktopAppCatalog.find(task);
        return entry != null ? context.getString(entry.fallbackLabelResId) : app != null ? app.label : task.packageName;
    }
}
