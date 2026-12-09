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
    private static final int WINDOWING_MODE_MULTI_WINDOW =
            FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW;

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
        applyWindow(service, displayId, taskId, bounds, densityDpi,
                WINDOWING_MODE_FREEFORM);
    }

    /**
     * Places a task as a Desktop window in place. {@code windowingMode} is freeform, or
     * MULTI_WINDOW for a captionless maximized window: on a display whose default is
     * fullscreen, the legacy WMShell caption decorates only freeform tasks.
     */
    static void applyWindow(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi,
            final int windowingMode) throws ReflectiveOperationException {
        applyWindow(service, displayId, taskId, bounds,
                FreeformApplication.TRANSITION, densityDpi, null, null, null,
                windowingMode);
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
        revealWindow(service, displayId, taskId, bounds, densityDpi, WINDOWING_MODE_FREEFORM);
    }

    /** Shows a task launched hidden as a freeform or captionless Desktop window. */
    static void revealWindow(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi,
            final int windowingMode) throws ReflectiveOperationException {
        applyWindow(
                service,
                displayId,
                taskId,
                bounds,
                FreeformApplication.OPEN_TRANSITION,
                densityDpi,
                null,
                null,
                null,
                windowingMode);
    }

    static void detachAndShowFreeform(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final Object sourceParentToken,
            final Object targetParentToken,
            final int densityDpi,
            final Float retainedScale)
            throws ReflectiveOperationException {
        detachAndShowWindow(service, displayId, taskId, bounds,
                sourceParentToken, targetParentToken, densityDpi, retainedScale,
                WINDOWING_MODE_FREEFORM);
    }

    /** Moves a task out of its fullscreen parent into a Desktop window; see {@link #applyWindow}. */
    static void detachAndShowWindow(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final Object sourceParentToken,
            final Object targetParentToken,
            final int densityDpi,
            final Float retainedScale,
            final int windowingMode)
            throws ReflectiveOperationException {
        applyWindow(
                service,
                displayId,
                taskId,
                bounds,
                FreeformApplication.DETACH_AND_SHOW_TRANSITION,
                densityDpi,
                sourceParentToken,
                targetParentToken,
                retainedScale,
                windowingMode);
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
        applyWindow(
                service,
                displayId,
                taskId,
                bounds,
                application,
                densityDpi,
                null,
                null,
                null,
                WINDOWING_MODE_FREEFORM);
    }

    private static void applyWindow(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final FreeformApplication application,
            final int densityDpi,
            final Object sourceParentToken,
            final Object targetParentToken,
            final Float retainedScale,
            final int windowingMode)
            throws ReflectiveOperationException {
        if (windowingMode != WINDOWING_MODE_FREEFORM
                && windowingMode != WINDOWING_MODE_MULTI_WINDOW) {
            throw new IllegalArgumentException(
                    "unsupported Desktop window mode " + windowingMode);
        }
        final boolean freeform = windowingMode == WINDOWING_MODE_FREEFORM;
        final Object task = HiddenTaskApi.requireTask(
                service, displayId, taskId);
        final Object taskToken = HiddenTaskApi.getTaskToken(task);
        final int currentMode = HiddenTaskApi.getTaskWindowingMode(task);
        // A window changing between freeform and captionless presentation keeps its place in the
        // stack: a background or minimized window stays where it is. Raising it is focus's job.
        final boolean presentationChange = application == FreeformApplication.TRANSITION
                && (currentMode == WINDOWING_MODE_MULTI_WINDOW
                        || currentMode == WINDOWING_MODE_FREEFORM && !freeform);
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        windowing.setWindowingMode(
                transaction, taskToken, windowingMode);
        // Firmware window scale belongs to freeform residency.
        (freeform ? FrameworkWindowGeometry.plan(task, bounds, retainedScale)
                : FrameworkWindowGeometry.unscaled(bounds))
                .apply(windowing, transaction, taskToken);
        DesktopTaskDensity.apply(
                windowing, transaction, taskToken, densityDpi);
        windowing.setForceTranslucent(transaction, taskToken, false);
        if (application
                == FreeformApplication.DETACH_AND_SHOW_TRANSITION) {
            windowing.setHidden(transaction, taskToken, false);
            // The fullscreen parent belongs to the long-lived shell observer.
            // Reparent, expose the destination workspace, and reveal the task
            // in one WMShell transition. A second task-selection transaction
            // can pause the client between its fullscreen-exit relayout and
            // first freeform frame.
            if (sourceParentToken != null) {
                windowing.setFocusable(
                        transaction, sourceParentToken, false);
            }
            if (targetParentToken != null) {
                windowing.setFocusable(
                        transaction, targetParentToken, true);
            }
            windowing.reparent(
                    transaction, taskToken, targetParentToken, true);
            if (targetParentToken != null) {
                windowing.reorder(transaction, targetParentToken, true);
            }
        }
        if (!presentationChange) {
            windowing.reorder(transaction, taskToken, true, true);
        }
        // Only a freeform window has a caption whose insets it must reserve.
        TaskCaptionInsetsCommand.addCaptionInsetOperation(
                transaction, taskToken, !freeform);
        final ShellWindowTransitionExecutor.SystemTransition transitionType =
                application == FreeformApplication.OPEN_TRANSITION
                        ? ShellWindowTransitionExecutor.SystemTransition.OPEN
                        : ShellWindowTransitionExecutor.SystemTransition.CHANGE;
        ShellWindowTransitionExecutor.startForShellAdoption(
                displayId, transitionType, transactionClass, transaction,
                (freeform ? "freeform-" : "captionless-") + application.name());
        if (freeform) {
            FrameworkWindowGeometry.finishPlacement(service, displayId, taskId, bounds);
        }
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
