package io.github.mekhontsev.magicdesk;

import android.util.Log;
import android.view.Display;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;

/** Owns serialized desktop activation and close transitions. */
final class DesktopSessionTransitionCoordinator {
    interface CompletionCallback {
        void onComplete(boolean success);
    }

    private static final String TAG = "MagicDeskDesktopOps";
    private static final long SESSION_CLOSE_TIMEOUT_SECONDS = 15L;

    private final SerializedDesktopOperationQueue mOperations;
    private final PlatformFeatures mFeatures;
    private final PlatformProjectionDriver mProjection;
    private final PlatformPhoneUiDriver mPhoneUi;
    private final DesktopTransitionGate mGate = new DesktopTransitionGate();
    private final DisplayRemovalRequests mRemovals = new DisplayRemovalRequests();

    DesktopSessionTransitionCoordinator(
            final SerializedDesktopOperationQueue operations,
            final PlatformFeatures features,
            final PlatformProjectionDriver projection,
            final PlatformPhoneUiDriver phoneUi) {
        if (operations == null || features == null || projection == null
                || phoneUi == null) {
            throw new IllegalArgumentException(
                    "desktop transition dependencies are required");
        }
        mOperations = operations;
        mFeatures = features;
        mProjection = projection;
        mPhoneUi = phoneUi;
    }

    boolean showPreferredDesktop() {
        return enqueueDesktopStart(this::showPreferredDesktopNow, null);
    }

    boolean showWiredDesktop() {
        return showWiredDesktop(DesktopSessionPolicy.USER);
    }

    boolean showWiredDesktop(final DesktopSessionPolicy policy) {
        if (!mFeatures.supportsDisplay(
                DesktopDisplayOutput.Kind.WIRED)) {
            throw new IllegalStateException(
                    "wired displays are unsupported by the current platform");
        }
        return enqueueDesktopStart(
                () -> {
                    try {
                        final DesktopDisplayInfo[] displays = ShellAccess.listDesktopDisplays();
                        final int displayId = ExternalDisplayController.findSource(displays, "wired");
                        if (displayId <= Display.DEFAULT_DISPLAY) {
                            return DesktopSessionController.ShowResult.failed("No connected wired display");
                        }
                        return startSelectedDisplayNow(displayId,
                                DesktopDisplayCatalog.require(displays, displayId, null).uniqueId, true, policy);
                    } catch (java.io.IOException error) {
                        return failedDisplayStart(error);
                    }
                }, null);
    }

    boolean showSimulatedDesktop() {
        return enqueueDesktopStart(SimulatedDesktopDisplayController::show, null);
    }

    boolean showDesktop(final DesktopDisplayInfo display) {
        return showDesktop(display, null);
    }

    boolean showDesktop(final DesktopDisplayInfo display, final TaskRepository.ActionCallback callback) {
        if (display == null || !display.canHostDesktop) {
            throw new IllegalArgumentException("an available desktop display is required");
        }
        return showDesktopOnDisplay(display.id, display.uniqueId, display.externalOutput(), callback);
    }

    boolean showDesktopOnDisplay(int displayId, String uniqueId, boolean extendIfMirroring,
            TaskRepository.ActionCallback callback) {
        return enqueueDesktopStart(
                () -> startSelectedDisplayNow(displayId, uniqueId, extendIfMirroring, DesktopSessionPolicy.USER),
                callback);
    }

    boolean showDesktop(final DesktopDisplayTarget target) {
        return showDesktop(target, DesktopSessionPolicy.USER);
    }

    boolean showDesktop(
            final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy) {
        return showDesktop(target, policy, null);
    }

    boolean showDesktop(final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy, final TaskRepository.ActionCallback callback) {
        if (target == null
                || target.workspaceDisplayId < Display.DEFAULT_DISPLAY) {
            throw new IllegalArgumentException(
                    "a prepared desktop display target is required");
        }
        if (!mFeatures.supportsDisplay(target.output.kind)) {
            throw new IllegalStateException(
                    "display target is unsupported by the current platform");
        }
        return enqueueDesktopStart(() -> DesktopDisplayDrivers.forTarget(target)
                .showReady(null, target, policy), callback);
    }

    void closeDesktop(
            final DesktopDisplayTarget target,
            final DesktopCloseMode mode,
            final CompletionCallback callback) {
        if (target == null || mode == null) {
            complete(callback, false);
            return;
        }
        if (!mGate.begin(DesktopTransitionGate.Operation.CLOSE)) {
            Log.i(TAG, "Another desktop transition is already in progress");
            complete(callback, false);
            return;
        }
        mOperations.execute(() -> beginDesktopClose(
                target, mode, callback));
    }

    void removeVirtualDisplay(final int displayId, final String uniqueId,
            final CompletionCallback callback) {
        DisplayRemovalRequests.validate(displayId, uniqueId);
        mOperations.execute(() -> {
            try {
                mRemovals.submit(displayId, uniqueId, DesktopDisplayCatalog.read(),
                        completion -> beginDisplayRemoval(displayId, uniqueId, completion::accept))
                        .thenAccept(success -> complete(callback, success));
            } catch (java.io.IOException | RuntimeException error) {
                CompatibilityDiagnostics.record("DISPLAY-VIRTUAL-002",
                        "Could not remove virtual display", error.getMessage(), error);
                complete(callback, false);
            }
        });
    }

    private void beginDisplayRemoval(final int displayId, final String uniqueId,
            final CompletionCallback callback) {
        final DesktopDisplayTarget active = DesktopRuntimeBridge.getDesktopTarget(displayId);
        if (active != null && active.workspaceDisplayId == displayId) {
            // Revalidate ownership before changing a session. The second call
            // takes the gate again; a competing Start rejects deletion safely.
            mOperations.execute(() -> {
                try {
                    if (DesktopDisplayCatalog.findForRemoval(displayId, uniqueId) == null) {
                        complete(callback, true);
                        return;
                    }
                    closeDesktop(active, DesktopCloseMode.CONTROL_PANEL, success -> {
                        if (success) {
                            beginDisplayRemoval(displayId, uniqueId, callback);
                        } else {
                            complete(callback, false);
                        }
                    });
                } catch (java.io.IOException | RuntimeException error) {
                    complete(callback, false);
                }
            });
            return;
        }
        if (!mGate.begin(DesktopTransitionGate.Operation.DISPLAY)) {
            complete(callback, false);
            return;
        }
        mOperations.execute(() -> {
            try {
                final DesktopDisplayInfo display = DesktopDisplayCatalog.findForRemoval(displayId, uniqueId);
                if (display == null) {
                    finishOperation(DesktopTransitionGate.Operation.DISPLAY);
                    complete(callback, true);
                    return;
                }
                if (DesktopRuntimeBridge.hasWorkspace(displayId)) {
                    throw new IllegalStateException("display still has an active desktop");
                }
                MagicDeskRuntime.releaseDisplayInput(displayId, released -> mOperations.execute(
                        () -> removePreparedDisplay(display, released, callback)));
            } catch (java.io.IOException | RuntimeException error) {
                CompatibilityDiagnostics.record("DISPLAY-VIRTUAL-002",
                        "Could not remove virtual display", error.getMessage(), error);
                finishOperation(DesktopTransitionGate.Operation.DISPLAY);
                complete(callback, false);
            }
        });
    }

    private void removePreparedDisplay(final DesktopDisplayInfo display, final boolean releasedInput,
            final CompletionCallback callback) {
        boolean success = false;
        try {
            if (DesktopDisplayCatalog.findForRemoval(display.id, display.uniqueId) == null) {
                success = true;
                return;
            }
            if (!releasedInput) {
                throw new IllegalStateException("could not release display input");
            }
            final WindowTransitionHealthDiagnostics.IdleResult idle =
                    WindowTransitionHealthDiagnostics.awaitDisplayIdle(
                            MagicDeskApplication.applicationContext(), display.id, 5_000L);
            if (!idle.idle) {
                throw new IllegalStateException("display transitions are not idle: " + idle.detail);
            }
            if ("overlay".equals(display.source)) {
                success = SimulatedDesktopDisplayController.release(display.id);
            } else {
                ShellAccess.removeVirtualDisplay(display);
                success = true;
            }
        } catch (java.io.IOException | RuntimeException error) {
            CompatibilityDiagnostics.record("DISPLAY-VIRTUAL-002",
                    "Could not remove virtual display", error.getMessage(), error);
        } finally {
            finishOperation(DesktopTransitionGate.Operation.DISPLAY);
            complete(callback, success);
        }
    }
    private void finishDesktopClose(
            final CompletionCallback callback,
            final boolean success) {
        finishOperation(DesktopTransitionGate.Operation.CLOSE);
        complete(callback, success);
    }

    boolean isSessionTransitionInProgress() {
        return mGate.isActive();
    }

    void restorePhoneAfterExternalDesktop() {
        mOperations.execute(() -> {
            // A new Start may have been queued after the removal callback.
            if (isSessionTransitionInProgress() || DesktopRuntimeBridge.hasWorkspaces()) {
                return;
            }
            PhoneControlPanelLauncher.openOnPhoneWithShell();
        });
    }

    void updateProjectionState() {
        mOperations.execute(this::synchronizeProjectionState);
    }

    private boolean synchronizeProjectionState() {
        final java.util.Set<PlatformProjectionDriver.Transport> transports =
                DesktopRuntimeBridge.workspaceTargets().stream()
                    .filter(target -> target.output.displayId > Display.DEFAULT_DISPLAY)
                    .map(target -> transportFor(target.output.kind))
                    .filter(value -> value != PlatformProjectionDriver.Transport.NONE)
                    .collect(java.util.stream.Collectors.toSet());
        return mProjection.setDesktopTransports(transports);
    }

    private void beginDesktopClose(
            final DesktopDisplayTarget target,
            final DesktopCloseMode mode,
            final CompletionCallback callback) {
        final DesktopSessionEndPlan plan;
        try {
            plan = DesktopSessionEndPlan.create(DesktopRuntimeBridge.getSessionSnapshot(target.workspaceDisplayId).workspace(),
                    target, mode, DesktopCompatibilitySettings.current().enabled(
                            DesktopCompatibilityPolicy.Option.PHONE_TASK_RECOVERY));
        } catch (RuntimeException error) {
            recordCloseFailure("Could not prepare session close", error);
            finishDesktopClose(callback, false);
            return;
        }
        // HOME ownership is the outer session lease. Release it before any
        // task, input, or display teardown so a partial close cannot trap the
        // user in a launcher that Android keeps restarting.
        boolean homeReleased = true;
        try {
            DesktopHomeRoleLease.releaseForSessionClose(target);
        } catch (java.io.IOException | RuntimeException error) {
            homeReleased = false;
            Log.w(TAG, "Could not restore HOME before desktop close", error);
            CompatibilityDiagnostics.record(
                    "DESKTOP-HOME-002",
                    "Could not restore the previous Home app",
                    error.getMessage(),
                    error);
        }
        // Closing a still-connected external desktop must release its phone
        // power override too; neither runtime shutdown nor display loss follows.
        boolean phoneRestored = true;
        try {
            phoneRestored = mPhoneUi.restorePhoneScreenForDisplay(target.workspaceDisplayId);
            if (!phoneRestored) {
                recordCloseFailure("Could not restore phone screen",
                        new IllegalStateException("phone screen restore failed"));
            }
        } catch (RuntimeException error) {
            phoneRestored = false;
            recordCloseFailure("Could not restore phone screen", error);
        }
        final boolean prepared = homeReleased && phoneRestored;
        try {
            MagicDeskRuntime.releaseDisplayInput(plan.workspace.workspaceDisplayId,
                    released -> mOperations.execute(() -> parkAndClose(
                            plan, prepared && released, callback)));
        } catch (RuntimeException error) {
            recordCloseFailure("Could not release desktop input", error);
            parkAndClose(plan, false, callback);
        }
    }

    private void parkAndClose(
            final DesktopSessionEndPlan plan,
            final boolean prepared,
            final CompletionCallback callback) {
        boolean protectionReleased = false;
        try {
            protectionReleased = MagicDeskRuntime.disableExternalTaskMigrationProtection(plan.workspace.workspaceDisplayId);
        } catch (RuntimeException error) {
            recordCloseFailure("Could not release desktop task protection", error);
        }
        final boolean ready = prepared && protectionReleased;
        try {
            MagicDeskRuntime.parkDesktopTasks(plan.workspace,
                    plan.tasks == DesktopSessionEndPlan.Tasks.RETURN_TO_DEFAULT_AND_REMEMBER,
                    () -> SecondaryDisplayWindowing.release(plan.workspace.workspaceDisplayId), parked -> {
                if (!parked) {
                    Log.w(TAG, "Desktop close continues after partial task parking");
                }
                mOperations.execute(() -> finishDesktopSessionClose(
                        plan, ready && parked, callback));
            });
        } catch (RuntimeException error) {
            recordCloseFailure("Could not park desktop tasks", error);
            finishDesktopSessionClose(
                    plan, false, callback);
        }
    }

    private void finishDesktopSessionClose(
            final DesktopSessionEndPlan plan,
            final boolean prepared,
            final CompletionCallback callback) {
        final DesktopDisplayTarget target = plan.workspace;
        boolean success = prepared;
        try {
            success &= closeDesktopSessionAndWait(target.workspaceDisplayId);
        } catch (RuntimeException error) {
            success = false;
            recordCloseFailure("Desktop close failed", error);
        }
        try {
            success &= synchronizeProjectionState();
        } catch (RuntimeException error) {
            success = false;
            recordCloseFailure("Could not restore projection state", error);
        }
        try {
            if (plan.recoverPhoneTasks && plan.needsPhoneRecovery()
                    && !DesktopRuntimeBridge.isLocalDesktopActiveOrStarting()) {
                int removedDisplay = Display.INVALID_DISPLAY;
                try {
                    if (!ExternalDisplayController.displayExists(target.workspaceDisplayId)) {
                        removedDisplay = target.workspaceDisplayId;
                    }
                } catch (java.io.IOException error) {
                    // Reconcile phone tasks, but do not claim tasks on an unobserved display.
                    success = false;
                    recordCloseFailure("Could not verify display removal", error);
                }
                final PhoneDesktopTaskRecovery.Result recovery =
                        PhoneDesktopTaskRecovery.recoverBlocking(
                                true, removedDisplay,
                                () -> !DesktopRuntimeBridge
                                        .isLocalDesktopActiveOrStarting());
                if (!recovery.success || recovery.cancelled) {
                    success = false;
                    CompatibilityDiagnostics.record(
                            "PHONE-TASK-005",
                            "Could not reconcile phone tasks after desktop close",
                            recovery.message);
                }
            }
        } catch (RuntimeException error) {
            success = false;
            recordCloseFailure("Could not recover phone tasks", error);
        }
        try {
            SecondaryDisplayWindowing.release(target.workspaceDisplayId);
        } catch (java.io.IOException | RuntimeException error) {
            success = false;
            CompatibilityDiagnostics.record("DISPLAY-WINDOWING-001",
                    "Could not restore secondary display default mode",
                    error.getMessage(), error);
        }
        if (target.isDefaultWorkspace()) {
            // The phone's HOME returns at the phone's own density, not the Desktop's.
            try {
                DesktopDisplayDensity.synchronize();
            } catch (java.io.IOException | RuntimeException error) {
                success = false;
                CompatibilityDiagnostics.record("DISPLAY-DPI-003",
                        "Could not update the Desktop density of the built-in display",
                        error.getMessage(), error);
            }
        }
        try {
            final DesktopHomeRoleLease.RestoredHomePresentation presentation =
                    DesktopHomeRoleLease.finishSessionClose(target);
            DesktopHomeRoleLease.presentRestoredHome(presentation);
        } catch (java.io.IOException | RuntimeException error) {
            success = false;
            Log.w(TAG, "Could not present HOME after desktop close", error);
            CompatibilityDiagnostics.record(
                    "DESKTOP-HOME-008",
                    "Could not show the restored Home app",
                    error.getMessage(),
                    error);
        }
        try {
            if (!DesktopRuntimeBridge.hasWorkspaces() && shouldOpenPhonePanel(
                    plan.destination, ControlActivity.isControlPanelVisible())) {
                PhoneControlPanelLauncher.openOnPhoneWithShell();
            }
        } catch (RuntimeException error) {
            success = false;
            recordCloseFailure("Could not show phone control panel", error);
        } finally {
            finishDesktopClose(callback, success);
        }
    }

    private static void recordCloseFailure(
            final String message, final Exception error) {
        Log.w(TAG, message, error);
        CompatibilityDiagnostics.record(
                "DESKTOP-CLOSE-001", message, error.getMessage(), error);
    }

    private static boolean closeDesktopSessionAndWait(
            final int displayId) {
        try {
            // EVENT_WAIT: window-state flush and host teardown; timeout fails this close.
            DesktopRuntimeBridge.closeDesktopWorkspace(displayId)
                    .get(SESSION_CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return true;
        } catch (TimeoutException error) {
            Log.w(TAG, "Desktop session close timed out for display="
                    + displayId);
        } catch (ExecutionException error) {
            recordCloseFailure("Could not close desktop on display " + displayId,
                    new IllegalStateException("Workspace teardown failed", error.getCause()));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            Log.w(TAG, "Desktop session close interrupted for display="
                    + displayId, error);
        }
        return false;
    }

    static boolean shouldOpenPhonePanel(
            final DesktopCloseMode mode,
            final boolean panelVisible) {
        return mode == DesktopCloseMode.CONTROL_PANEL && !panelVisible;
    }

    private DesktopSessionController.ShowResult showPreferredDesktopNow() {
        final boolean wiredSupported = mFeatures.supportsDisplay(
                DesktopDisplayOutput.Kind.WIRED);
        final boolean wirelessSupported = mFeatures.supportsDisplay(
                DesktopDisplayOutput.Kind.WIRELESS);
        if (wiredSupported || wirelessSupported) {
            try {
                final DesktopDisplayInfo[] displays = ShellAccess.listDesktopDisplays();
                final int wired = wiredSupported ? ExternalDisplayController.findSource(displays, "wired") : -1;
                if (wired > Display.DEFAULT_DISPLAY) {
                    return startSelectedDisplayNow(wired,
                            DesktopDisplayCatalog.require(displays, wired, null).uniqueId,
                            true, DesktopSessionPolicy.USER);
                }
                final int wireless = wirelessSupported ? ExternalDisplayController.findSource(displays, "wireless") : -1;
                if (wireless > Display.DEFAULT_DISPLAY) {
                    return startSelectedDisplayNow(wireless,
                            DesktopDisplayCatalog.require(displays, wireless, null).uniqueId,
                            true, DesktopSessionPolicy.USER);
                }
            } catch (java.io.IOException error) {
                return DesktopSessionController.ShowResult.failed(ShellAccess.usefulMessage(error));
            }
        }
        if (mFeatures.supportsDisplay(
                DesktopDisplayOutput.Kind.SIMULATED)) {
            return SimulatedDesktopDisplayController.show();
        }
        Log.i(TAG, "No desktop display is available");
        return DesktopSessionController.ShowResult.failed("No desktop display is available");
    }

    private DesktopSessionController.ShowResult startSelectedDisplayNow(
            int displayId, String uniqueId, boolean extendIfMirroring, DesktopSessionPolicy policy) {
        try {
            RuntimeCapabilities.requireDesktop();
            var display = DesktopDisplayCatalog.require(displayId, uniqueId);
            var target = display.target();
            if (!mFeatures.supportsDisplay(target.output.kind)) {
                return DesktopSessionController.ShowResult.failed(
                        "Display target is unsupported by the current platform");
            }
            if (extendIfMirroring && display.externalOutput()) {
                ExternalDisplayExtension.extendIfMirroring(true);
                display = DesktopDisplayCatalog.require(displayId, uniqueId);
                target = display.target();
                if (!mFeatures.supportsDisplay(target.output.kind)) {
                    return DesktopSessionController.ShowResult.failed(
                            "Display target is unsupported by the current platform");
                }
            }
            return DesktopDisplayDrivers.forTarget(target).showReady(null, target, policy);
        } catch (java.io.IOException error) {
            return failedDisplayStart(error);
        }
    }

    private static DesktopSessionController.ShowResult failedDisplayStart(java.io.IOException error) {
        CompatibilityDiagnostics.record("DISPLAY-START-001",
                "Selected display is unavailable", error.getMessage(), error);
        return DesktopSessionController.ShowResult.failed(ShellAccess.usefulMessage(error));
    }

    private boolean enqueueDesktopStart(final java.util.function.Supplier<DesktopSessionController.ShowResult> action,
            final TaskRepository.ActionCallback callback) {
        if (!mGate.begin(DesktopTransitionGate.Operation.START)) {
            Log.i(TAG, "Another desktop transition is already in progress");
            if (callback != null) callback.onComplete(new TaskRepository.ActionResult(false,
                    "Another desktop transition is already in progress"));
            return false;
        }
        mOperations.execute(() -> {
            final TaskRepository.ActionResult result;
            try {
                final DesktopSessionController.ShowResult shown = action.get();
                synchronizeProjectionState();
                result = new TaskRepository.ActionResult(shown.ready,
                        shown.ready ? "Desktop opened" : shown.error);
            } catch (RuntimeException error) {
                finishOperation(DesktopTransitionGate.Operation.START);
                CompatibilityDiagnostics.record("DISPLAY-START-001", "Desktop start failed",
                        ShellAccess.usefulMessage(error), error);
                if (callback != null) callback.onComplete(new TaskRepository.ActionResult(false,
                        ShellAccess.usefulMessage(error)));
                return;
            }
            finishOperation(DesktopTransitionGate.Operation.START);
            if (callback != null) callback.onComplete(result);
        });
        return true;
    }

    private static PlatformProjectionDriver.Transport transportFor(
            final DesktopDisplayOutput.Kind kind) {
        if (kind == DesktopDisplayOutput.Kind.WIRED) {
            return PlatformProjectionDriver.Transport.WIRED;
        }
        if (kind == DesktopDisplayOutput.Kind.WIRELESS) {
            return PlatformProjectionDriver.Transport.WIRELESS;
        }
        return PlatformProjectionDriver.Transport.NONE;
    }

    private void finishOperation(final DesktopTransitionGate.Operation operation) {
        if (mGate.finish(operation)) {
            DesktopAutomationEventJournal.record("desktop", "transition_finished", true,
                    operation.name());
            MagicDeskRuntime.desktopTransitionFinished();
        }
    }

    private static void complete(
            final CompletionCallback callback,
            final boolean success) {
        if (callback != null) {
            callback.onComplete(success);
        }
    }
}
