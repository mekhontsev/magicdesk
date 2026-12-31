package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.graphics.Rect;

/**
 * Owns task visibility boundaries used while shell changes window hierarchy.
 *
 * <p>A prepared task is hidden synchronously and is revealed only by the
 * transition that establishes its final mode, parent, and bounds. Callers own
 * the higher-level lifecycle and must roll a hidden task back on failure.
 */
@SuppressLint({"BlockedPrivateApi", "PrivateApi"})
final class ShellPreparedTaskTransition {
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_FREEFORM = 5;

    private enum FreeformApplication {
        TRANSITION,
        OPEN_TRANSITION,
        DETACH_AND_SHOW_TRANSITION
    }

    private enum FullscreenApplication {
        HIDE_SYNC,
        SHOW_TRANSITION
    }

    private ShellPreparedTaskTransition() {
    }

    static void applyFreeform(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds) throws ReflectiveOperationException {
        applyFreeform(
                service,
                displayId,
                taskId,
                bounds,
                DesktopTaskDensity.UNCHANGED);
    }

    static void applyFreeform(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi) throws ReflectiveOperationException {
        applyFreeform(
                service,
                displayId,
                taskId,
                bounds,
                FreeformApplication.TRANSITION,
                densityDpi);
    }

    static void revealFreeform(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds) throws ReflectiveOperationException {
        revealFreeform(
                service,
                displayId,
                taskId,
                bounds,
                DesktopTaskDensity.UNCHANGED);
    }

    static void revealFreeform(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi) throws ReflectiveOperationException {
        applyFreeform(
                service,
                displayId,
                taskId,
                bounds,
                FreeformApplication.OPEN_TRANSITION,
                densityDpi);
    }

    static void detachAndShowFreeform(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final Object sourceParentToken,
            final int densityDpi,
            final Float retainedScale)
            throws ReflectiveOperationException {
        applyFreeform(
                service,
                displayId,
                taskId,
                bounds,
                FreeformApplication.DETACH_AND_SHOW_TRANSITION,
                densityDpi,
                sourceParentToken,
                retainedScale);
    }

    static void prepareFullscreen(
            final Object service,
            final int displayId,
            final int taskId) throws ReflectiveOperationException {
        applyPreparedFullscreen(
                service,
                displayId,
                taskId,
                FullscreenApplication.HIDE_SYNC);
    }

    static void hideCurrentTask(
            final Object service,
            final int displayId,
            final int taskId) throws ReflectiveOperationException {
        final Object taskToken = HiddenTaskApi.requireTaskToken(
                service, displayId, taskId);
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        // Preserve the current mode so the reveal transition retains a real
        // freeform/fullscreen boundary for WMShell to rebuild decorations.
        windowing.setHidden(transaction, taskToken, true);
        ShellWindowTransitionExecutor.applySynchronized(
                service, transactionClass, transaction);
    }

    static void showPreparedFullscreen(
            final Object service,
            final int displayId,
            final int taskId) throws ReflectiveOperationException {
        applyPreparedFullscreen(
                service,
                displayId,
                taskId,
                FullscreenApplication.SHOW_TRANSITION);
    }

    static void restorePreparedTask(
            final Object service,
            final int displayId,
            final int taskId,
            final int windowingMode,
            final FrameworkWindowGeometry.Plan geometry) throws ReflectiveOperationException {
        FrameworkWindowCommitBarrier.awaitSystemTransitions();
        final Object taskToken = HiddenTaskApi.requireTaskToken(
                service, displayId, taskId);
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        windowing.setWindowingMode(transaction, taskToken, windowingMode);
        geometry.apply(windowing, transaction, taskToken);
        windowing.setHidden(transaction, taskToken, false);
        windowing.reorder(transaction, taskToken, true, true);
        TaskCaptionInsetsCommand.addCaptionInsetOperation(
                transaction,
                taskToken,
                windowingMode != WINDOWING_MODE_FREEFORM);
        // Recovery changes geometry and reveals the task just like a normal
        // placement; WMShell must restore its surface and decoration too.
        ShellWindowTransitionExecutor.startForShellAdoption(
                displayId, ShellWindowTransitionExecutor.SystemTransition.CHANGE,
                transactionClass, transaction, "restore-prepared-task");
        FrameworkWindowCommitBarrier.awaitSystemTransitions();
    }

    private static void applyFreeform(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final FreeformApplication application,
            final int densityDpi)
            throws ReflectiveOperationException {
        applyFreeform(
                service,
                displayId,
                taskId,
                bounds,
                application,
                densityDpi,
                null,
                null);
    }

    private static void applyFreeform(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final FreeformApplication application,
            final int densityDpi,
            final Object sourceParentToken,
            final Float retainedScale)
            throws ReflectiveOperationException {
        final Object task = HiddenTaskApi.requireTask(
                service, displayId, taskId);
        final Object taskToken = HiddenTaskApi.getTaskToken(task);
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        final boolean detach = application == FreeformApplication.DETACH_AND_SHOW_TRANSITION;
        final var geometry = FrameworkWindowGeometry.plan(task, bounds, retainedScale);
        DesktopTaskDensity.apply(
                windowing, transaction, taskToken, densityDpi);
        windowing.setForceTranslucent(transaction, taskToken, false);
        if (detach) {
            // Reveal and select the task in the same transition. A second
            // selection can pause the client before its first freeform frame.
            windowing.setHidden(transaction, taskToken, false);
            if (sourceParentToken != null) {
                windowing.setFocusable(transaction, sourceParentToken, false);
            }
        }
        placeFreeform(windowing, transaction, taskToken, displayId, taskId, geometry, detach);
        TaskCaptionInsetsCommand.addCaptionInsetOperation(transaction, taskToken, false);
        final ShellWindowTransitionExecutor.SystemTransition transitionType =
                application == FreeformApplication.OPEN_TRANSITION
                        ? ShellWindowTransitionExecutor.SystemTransition.OPEN
                        : ShellWindowTransitionExecutor.SystemTransition.CHANGE;
        ShellWindowTransitionExecutor.startForShellAdoption(
                displayId, transitionType, transactionClass, transaction,
                "freeform-" + application.name());
        FrameworkWindowGeometry.finishPlacement(service, displayId, taskId, bounds);
    }

    private static void placeFreeform(
            final FrameworkWindowingApi windowing,
            final Object transaction,
            final Object taskToken,
            final int displayId,
            final int taskId,
            final FrameworkWindowGeometry.Plan geometry,
            final boolean detach) throws ReflectiveOperationException {
        if (detach && PlatformDrivers.current().windowing().resetsModeOnReparent()) {
            // WM applies mode changes before hierarchy operations. The existing-task
            // launch must own both, or either parent can expose the wrong mode.
            final var options = TaskDisplayAreaLaunchCommand.existingTaskOptions(
                    displayId, WINDOWING_MODE_FREEFORM, geometry.logicalBounds, null);
            FrameworkActivityLaunchApi.setTaskDisplayAreaFeature(options,
                    TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId());
            windowing.startTask(transaction, taskId, options.toBundle());
            return;
        }
        windowing.setWindowingMode(transaction, taskToken, WINDOWING_MODE_FREEFORM);
        geometry.apply(windowing, transaction, taskToken);
        if (detach) windowing.reparent(transaction, taskToken, null, true);
        windowing.reorder(transaction, taskToken, true, true);
    }

    private static void applyPreparedFullscreen(
            final Object service,
            final int displayId,
            final int taskId,
            final FullscreenApplication application)
            throws ReflectiveOperationException {
        final boolean hidden = application == FullscreenApplication.HIDE_SYNC;
        final Object taskToken = HiddenTaskApi.requireTaskToken(
                service, displayId, taskId);
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        windowing.setWindowingMode(
                transaction, taskToken, WINDOWING_MODE_FULLSCREEN);
        windowing.setBounds(transaction, taskToken, new Rect());
        // Preparation preserves density; the destination transition owns it.
        windowing.setForceTranslucent(transaction, taskToken, false);
        windowing.setHidden(transaction, taskToken, hidden);
        windowing.reorder(transaction, taskToken, true, true);
        TaskCaptionInsetsCommand.addCaptionInsetOperation(
                transaction,
                taskToken,
                true);
        if (application != FullscreenApplication.SHOW_TRANSITION) {
            ShellWindowTransitionExecutor.applySynchronized(
                    service, transactionClass, transaction);
        } else {
            ShellWindowTransitionExecutor.startForShellAdoption(
                    displayId,
                    ShellWindowTransitionExecutor.SystemTransition.TO_FRONT,
                    transactionClass,
                    transaction,
                    "show-prepared-fullscreen");
        }
    }
}
