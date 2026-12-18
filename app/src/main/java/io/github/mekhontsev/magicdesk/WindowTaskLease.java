package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Display;

/** Return a borrowed task before Android destroys the contents of its private display. */
final class WindowTaskLease {
    private final Object service;
    private final int window;
    private final FrameworkTaskSnapshot origin;
    private final String originDisplay;
    private final FrameworkWindowingApi placement;
    private final IBinder identity;

    WindowTaskLease(int window, int source, String uniqueId, int taskId, int userId, ComponentName activity)
            throws ReflectiveOperationException {
        service = HiddenTaskApi.getService();
        this.window = window;
        originDisplay = uniqueId;
        origin = FrameworkTaskSnapshotSource.findTask(service, source, taskId);
        if (origin == null || origin.displayId != source || !owns(origin, userId, activity.getPackageName())
                || !activity.getPackageName().equals(origin.topPackage)
                || origin.windowingMode != FrameworkTaskSnapshot.WINDOWING_MODE_FULLSCREEN
                    && origin.windowingMode != FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM)
            throw new IllegalStateException("The selected application task is no longer available");
        // Establish that we can identify and reorder the borrowed task before moving it.
        placement = FrameworkWindowingApi.placement();
        identity = placement.tokenIdentity(HiddenTaskApi.getTaskToken(origin.task));
        if (identity == null) throw new IllegalStateException("Cannot identify the selected task");
    }

    private static boolean owns(FrameworkTaskSnapshot task, int user, String name) {
        return task.userId == user && name.equals(task.packageName)
                && task.activityType == FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD;
    }

    void moveIn() throws ReflectiveOperationException {
        if (origin.windowingMode == FrameworkTaskSnapshot.WINDOWING_MODE_FULLSCREEN)
            FrameworkActivityLaunchApi.startExisting(service, origin.taskId,
                    FrameworkActivityLaunchApi.options(window, true, null));
        else FrameworkActivityLaunchApi.moveTask(service, origin.taskId, origin.displayId, window, origin.userId, null);
    }

    void returnTask(DesktopDisplayInfo[] displays) throws ReflectiveOperationException {
        var current = FrameworkTaskSnapshotSource.findTask(service, window, origin.taskId);
        if (current == null || !owns(current, origin.userId, origin.packageName)) return;
        int destination = Display.DEFAULT_DISPLAY;
        for (var display : displays) {
            if (display.id == origin.displayId && originDisplay.equals(display.uniqueId)) destination = display.id;
        }
        Rect bounds = destination == origin.displayId
                && origin.windowingMode == FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM ? origin.bounds : null;
        Object token = HiddenTaskApi.getTaskToken(current.task);
        if (!identity.equals(placement.tokenIdentity(token))) return;
        var options = FrameworkActivityLaunchApi.options(destination, bounds == null, bounds);
        Object transaction = placement.newTransaction();
        // Recents brings a task to the front even with avoidMoveToFront. On earlier
        // organizers the move cannot be included in the ordering transaction.
        configureReturn(placement, transaction, token, current.taskId, options.toBundle(), bounds);
        if (!placement.canStartTask()) FrameworkActivityLaunchApi.startExisting(service, current.taskId, options);
        ShellWindowTransitionExecutor.applyHierarchy(service, placement.transactionClass(), transaction);
        FrameworkWindowCommitBarrier.awaitSystemTransitions();
        if (HiddenTaskApi.findTask(service, window, origin.taskId) != null)
            throw new IllegalStateException("Android did not return the application to its original display");
    }

    static void configureReturn(FrameworkWindowingApi api, Object transaction, Object token, int taskId,
            Bundle options, Rect bounds) throws ReflectiveOperationException {
        if (bounds != null) {
            api.setWindowingMode(transaction, token, FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM);
            api.setBounds(transaction, token, bounds);
        }
        if (api.canStartTask()) api.startTask(transaction, taskId, options);
        api.reorder(transaction, token, false);
    }
}
