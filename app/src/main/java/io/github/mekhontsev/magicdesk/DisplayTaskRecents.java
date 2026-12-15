package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import java.util.HashMap;
import java.util.Map;

/** A presented virtual source keeps its graphics hosts behind the output's Recents entry. */
final class DisplayTaskRecents {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final java.util.Set<Integer> SOURCES = new java.util.HashSet<>();
    private static final Map<Integer, Boolean> ORIGINAL_FLAGS = new HashMap<>();
    private static boolean refreshPending;

    static void presentationChanged(DisplayPresentations.Session session) {
        if (!session.closed && session.ready && session.outputAttachment && session.taskId >= 0
                && session.source.id != Display.DEFAULT_DISPLAY
                && DisplayPresentationMode.forSource(session.source) == DisplayPresentationMode.DIRECT) {
            // Closing/switching an output does not turn retained source windows into phone windows.
            // The source's display-removal event, not the Viewer's Surface lifetime, ends this role.
            int id = session.source.id;
            if (SOURCES.add(id)) DisplayConnections.watch(id, () -> sourceRemoved(id));
        }
        requestRefresh();
    }

    private static void sourceRemoved(int id) {
        SOURCES.remove(id);
        requestRefresh();
    }

    static void hostChanged() {
        if (!SOURCES.isEmpty() || !ORIGINAL_FLAGS.isEmpty()) requestRefresh();
    }

    private static void requestRefresh() {
        if (refreshPending) return;
        refreshPending = true;
        MAIN.post(() -> {
            refreshPending = false;
            DesktopTaskDescription.refresh();
        });
    }

    static boolean represented(Activity activity) {
        Display display = activity.getDisplay();
        return activity instanceof HostedWindowPresentation.ContentHost
                && display != null && display.isValid() && display.getDisplayId() != Display.DEFAULT_DISPLAY
                && SOURCES.contains(display.getDisplayId());
    }

    /** Overrides belong to tasks, so Activity recreation cannot lose the original flag. */
    static void update(Activity activity) {
        int taskId = activity.getTaskId();
        Boolean original = ORIGINAL_FLAGS.get(taskId);
        boolean exclude = represented(activity);
        if (exclude == (original != null)) return;
        try {
            for (ActivityManager.AppTask task : activity.getSystemService(ActivityManager.class).getAppTasks()) {
                ActivityManager.RecentTaskInfo info = AndroidAppTasks.info(task);
                if (info == null || info.taskId != taskId) continue;
                if (activity.getDisplay() == null) return;
                boolean excluded = info.baseIntent != null
                        && (info.baseIntent.getFlags() & Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS) != 0;
                if (exclude) {
                    if (!excluded && !AndroidAppTasks.setExcluded(task, true)) return;
                    ORIGINAL_FLAGS.put(taskId, excluded);
                    return;
                }
                if (excluded && !original) AndroidAppTasks.setExcluded(task, false);
                ORIGINAL_FLAGS.remove(taskId);
                return;
            }
        } catch (RuntimeException error) {
            CompatibilityDiagnostics.record("DISPLAY-RECENTS-001", "Could not update presented task in Recents",
                    "task=" + activity.getTaskId() + " | " + ShellAccess.usefulMessage(error));
        }
    }

    static void forget(Activity activity) {
        if (activity.isFinishing()) ORIGINAL_FLAGS.remove(activity.getTaskId());
    }
}
