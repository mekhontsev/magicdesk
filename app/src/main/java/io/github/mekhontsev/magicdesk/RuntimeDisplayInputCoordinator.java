package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Handler;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;

import java.io.IOException;

/** Shared display input; Desktop preparation is one explicit acquisition source. */
final class RuntimeDisplayInputCoordinator {
    private static final String TAG = "MagicDeskInputRuntime";
    private static final String SETTINGS = "/system/bin/settings";
    private static final String SHOW_IME_WITH_HARD_KEYBOARD =
            "show_ime_with_hard_keyboard";

    private final Runnable mHardwareKeyboardChanged;
    private final Context mContext;
    private final RuntimeInputCoordinator mInputDevices;
    private final DisplayInputSession mInputSession;
    private final DisplayInputRequests mRequests;
    private final PointerEdgeCrossing mEdgeCrossing;

    private boolean mHasHardwareKeyboard;
    private boolean mHasExternalMouse;
    private volatile int mInputDisplayId = Display.INVALID_DISPLAY;
    private final DisplayInputTarget mTarget = new DisplayInputTarget();
    private boolean mShowImeOverrideActive;
    private boolean mLastReportedPointerReady;
    private boolean mPointerReleaseExpected;
    private String mPreviousShowImeWithHardKeyboard;
    private boolean mDestroyed;
    private TaskRepository.ActionCallback mSelectionCompletion;

    RuntimeDisplayInputCoordinator(
            final Context context,
            final Handler handler,
            final DisplayInputRequests requests,
            final Runnable hardwareKeyboardChanged) {
        mRequests = requests;
        mContext = context;
        mHardwareKeyboardChanged = hardwareKeyboardChanged;
        mInputDevices = new RuntimeInputCoordinator(
                context, handler, this::handleInputStateChanged);
        mInputSession = new DisplayInputSession(context, handler, this::handleInputSessionStateChanged,
                error -> android.widget.Toast.makeText(mContext,
                        mContext.getString(R.string.keyboard_placement_failed, error),
                        android.widget.Toast.LENGTH_LONG).show());
        mEdgeCrossing = new PointerEdgeCrossing(context, handler, new PointerEdgeCrossing.Input() {
            @Override public int readyDisplay() {
                return mInputDisplayId >= 0 && mInputSession.isRoutingReady(mInputDisplayId)
                        ? mInputDisplayId : Display.INVALID_DISPLAY;
            }
            @Override public boolean crossTo(final int displayId, final Runnable ready) {
                return RuntimeDisplayInputCoordinator.this.crossTo(displayId, ready);
            }
            @Override public boolean nudge(final float dx, final float dy) {
                return nudgeCrossingPointer(dx, dy);
            }
            @Override public void setActive(final boolean active) {
                setPointerCrossingActive(active);
            }
        });
    }

    void refreshSettings(final MagicDeskSettings.Values settings, final Runnable completion) {
        mInputSession.setKeyboardOnAppDisplay(settings.keyboardOnAppDisplay, completion);
        mEdgeCrossing.refreshSettings(settings.pointerCrossesDisplays);
    }

    void start() {
        final RuntimeInputCoordinator.Snapshot inputState =
                mInputDevices.start();
        mHasHardwareKeyboard = inputState.hardwareKeyboard;
        mHasExternalMouse = inputState.externalMouse;
        logInputState();
        mEdgeCrossing.start();
        Log.i(TAG, "started, hardwareKeyboard=" + mHasHardwareKeyboard
                + " externalMouse=" + mHasExternalMouse);
    }

    void destroy() {
        if (mDestroyed) return;
        mDestroyed = true;
        ResourceCleanup.run(mRequests::invalidate, () -> completeSelection(false, "input runtime is closed"),
                mEdgeCrossing::stop, mInputDevices::stop, mInputSession::destroy, this::restoreShowImeOverride);
    }

    boolean hasHardwareKeyboard() {
        return mHasHardwareKeyboard;
    }

    void scheduleDeviceRefresh() {
        mInputDevices.scheduleRefresh();
    }

    void reconcileRuntime() {
        if (mDestroyed) { return; }
        final java.util.Map<Integer, String> workspaces = new java.util.LinkedHashMap<>();
        for (final var state : DesktopRuntimeBridge.getWorkspaces()) {
            if (state.target() == null) { continue; }
            final var workspace = DesktopRuntimeBridge.getWorkspaceRuntime(state.target().workspaceDisplayId);
            if (workspace != null) { workspaces.put(workspace.displayId, workspace.id); }
        }
        final int previous = mTarget.requestedDisplay();
        mTarget.reconcile(workspaces);
        if (!ShellAccess.isReady()) { mTarget.release(mTarget.requestedDisplay()); }
        if (previous != mTarget.requestedDisplay()) mRequests.invalidate();
        updateInputBridges();
        updateShowImeOverride();
    }

    void selectDisplay(final int displayId, final TaskRepository.ActionCallback completion) {
        if (mDestroyed) { throw new IllegalStateException("input runtime is closed"); }
        mTarget.select(displayId);
        final var previous = mSelectionCompletion;
        mSelectionCompletion = completion;
        try {
            updateInputBridges();
            mInputSession.retryFailedSelection();
            updateShowImeOverride();
        } catch (RuntimeException failure) {
            // The caller reports a rejected setup; no later event may complete it again.
            if (mSelectionCompletion == completion) mSelectionCompletion = null;
            throw failure;
        } finally {
            // A superseded observer may immediately select a third display.
            notifySelection(previous, false, "input selection was superseded");
        }
        finishSelectionIfSettled();
    }

    /**
     * Pointer edge crossing: an explicit selection of the neighboring display that moves the
     * existing route in place instead of releasing and reacquiring it. {@code ready} runs on
     * the handler once the devices follow the new display.
     */
    boolean crossTo(final int displayId, final Runnable ready) {
        if (mDestroyed || mInputDisplayId < 0 || displayId < 0 || displayId == mInputDisplayId
                || !ShellAccess.isReady() || mInputSession.transitioning()
                || !mInputSession.isRoutingReady(mInputDisplayId)) {
            return false;
        }
        try {
            mTarget.select(displayId);
        } catch (IllegalStateException notPrepared) {
            return false;
        }
        completeSelection(false, "input selection was superseded");
        mRequests.invalidate();
        final int previous = mInputDisplayId;
        mInputDisplayId = displayId;
        mPointerReleaseExpected = true;
        PhoneTouchpadController.release(previous);
        mInputSession.retarget(displayId, mTarget.desktopShortcuts(), ready);
        updateShowImeOverride();
        DesktopAutomationEventJournal.record("input", "pointer_crossed", true,
                "from=" + previous + " to=" + displayId);
        return true;
    }

    void setPointerCrossingActive(final boolean active) {
        if (!mDestroyed) mInputSession.setPointerHelper(active);
    }

    boolean nudgeCrossingPointer(final float dx, final float dy) {
        return !mDestroyed && mInputSession.nudgePointer(dx, dy);
    }

    private void finishSelectionIfSettled() {
        if (mSelectionCompletion == null || mInputSession.transitioning()) return;
        final boolean ready = mInputSession.error().isEmpty()
                && mInputSession.readyDisplay() == mTarget.requestedDisplay();
        completeSelection(ready, ready ? "input target ready" : mInputSession.error().isEmpty()
                ? "input selection was superseded" : mInputSession.error());
    }

    private void completeSelection(boolean success, String message) {
        final TaskRepository.ActionCallback callback = mSelectionCompletion;
        mSelectionCompletion = null;
        notifySelection(callback, success, message);
    }

    private static void notifySelection(TaskRepository.ActionCallback callback, boolean success, String message) {
        if (callback == null) return;
        try {
            callback.onComplete(new TaskRepository.ActionResult(success, message));
        } catch (RuntimeException failure) {
            Log.w(TAG, "Input selection observer failed", failure);
        }
    }

    int requestedDisplay() { return mInputDisplayId; }
    int readyDisplay() { return mInputSession.readyDisplay(); }
    void showKeyboard(int displayId, TaskRepository.ActionCallback completion) {
        mInputSession.showKeyboard(displayId, completion);
    }
    boolean transitioning() { return mInputSession.transitioning(); }
    String error() { return mInputSession.error(); }
    String keyboardPlacementError() { return mInputSession.keyboardPlacementError(); }

    void reconcileSoftwareKeyboardPolicy() {
        if (!mDestroyed) {
            updateShowImeOverride();
        }
    }

    boolean isPointerTransportReady(int displayId) {
        return isInputDisplay(displayId) && mInputSession.isPointerReady(displayId);
    }

    boolean isFullShortcutMode() {
        return !mDestroyed && DesktopShortcutService.isReady();
    }

    DesktopPointerState pointerState(
            final int displayId,
            final String provider) {
        final boolean active = isInputDisplay(displayId);
        final boolean relayRequired = active && controlsExternalDisplay();
        final boolean relayReady = active
                && mInputSession.isPointerReady(displayId);
        final boolean routingReady = active
                && mInputSession.isRoutingReady(displayId);
        final PointerPosition position = active
                ? ShellAccess.observeMousePosition() : null;
        return new DesktopPointerState(
                displayId,
                provider,
                relayRequired,
                relayReady,
                routingReady,
                position);
    }

    DesktopInputDiagnostics.Snapshot captureDiagnostics(
            final String pointerProvider) {
        if (mDestroyed) {
            return DesktopInputDiagnostics.Snapshot.unavailable();
        }
        final int displayId = mInputDisplayId;
        // Observe the pointer before the report waits for native relay replies.
        final DesktopPointerState pointer = pointerState(
                displayId, pointerProvider);
        return new DesktopInputDiagnostics.Snapshot(
                displayId, mInputSession.captureMouseDiagnostics(),
                DesktopShortcutService.captureDiagnostics(), pointer);
    }

    void onDesktopPrepared(final DesktopWorkspaceRuntime workspace) {
        if (mDestroyed || workspace == null || workspace.isClosed()) { return; }
        final int previous = mTarget.requestedDisplay();
        mTarget.prepared(workspace.displayId, workspace.id);
        if (previous != mTarget.requestedDisplay()) mRequests.invalidate();
        updateInputBridges();
        updateShowImeOverride();
    }

    void releaseForSessionClose(final int displayId, final java.util.function.Consumer<Boolean> completion) {
        mRequests.release(displayId);
        if (!mTarget.release(displayId)) {
            completion.accept(true);
            return;
        }
        mInputDisplayId = Display.INVALID_DISPLAY;
        mPointerReleaseExpected = true;
        final var previous = mSelectionCompletion;
        mSelectionCompletion = null;
        boolean prepared = true;
        try {
            PhoneTouchpadController.release(displayId);
            updateShowImeOverride();
        } catch (RuntimeException error) {
            prepared = false;
            CompatibilityDiagnostics.record("INPUT-CLOSE-001",
                    "Could not release input presentation", error.getMessage(), error);
        }
        final boolean ready = prepared;
        try {
            mInputSession.stop(released -> completion.accept(ready && released));
        } catch (RuntimeException error) {
            CompatibilityDiagnostics.record("INPUT-CLOSE-001",
                    "Could not stop display input", error.getMessage(), error);
            completion.accept(false);
        } finally {
            notifySelection(previous, false, "input target was released");
        }
    }

    boolean movePointer(
            final int displayId,
            final float deltaX,
            final float deltaY) {
        return isPointerTransportReady(displayId)
                && mInputSession.movePointer(deltaX, deltaY);
    }

    boolean setPointerButtonPressed(
            final int displayId,
            final int button,
            final boolean pressed) {
        return button == MotionEvent.BUTTON_PRIMARY && isPointerTransportReady(displayId)
                && mInputSession.setPrimaryButtonPressed(pressed);
    }

    boolean clickPointer(final int displayId, final int button) {
        return isPointerTransportReady(displayId) && mInputSession.clickPointer(button);
    }

    boolean scrollPointer(final int displayId, final float amount) {
        return isPointerTransportReady(displayId)
                && mInputSession.scrollPointer(amount);
    }


    private boolean isInputDisplay(final int displayId) {
        return !mDestroyed && displayId >= Display.DEFAULT_DISPLAY
                && displayId == mInputDisplayId;
    }

    private void handleInputStateChanged(
            final RuntimeInputCoordinator.Snapshot inputState,
            final boolean keyboardChanged,
            final boolean mouseChanged,
            final boolean inputInventoryChanged) {
        if (!keyboardChanged && !mouseChanged && !inputInventoryChanged) {
            return;
        }
        mHasHardwareKeyboard = inputState.hardwareKeyboard;
        mHasExternalMouse = inputState.externalMouse;
        Log.i(TAG, "hardwareKeyboard=" + mHasHardwareKeyboard
                + " externalMouse=" + mHasExternalMouse
                + " inputInventoryChanged=" + inputInventoryChanged);
        logInputState();
        if (keyboardChanged) {
            mHardwareKeyboardChanged.run();
        }
        updateInputBridges();
        refreshInputSources();
    }

    private void handleInputSessionStateChanged() {
        if (!mDestroyed) {
            finishSelectionIfSettled();
            DesktopAutomationEventJournal.record("input", "routing_changed", mInputSession.error().isEmpty(),
                    "requested=" + mInputDisplayId + " ready=" + mInputSession.readyDisplay());
            final boolean ready = mInputSession.isPointerReady(
                    mInputDisplayId);
            if (ready != mLastReportedPointerReady) {
                mLastReportedPointerReady = ready;
                final boolean released = !ready && mPointerReleaseExpected;
                mPointerReleaseExpected = false;
                final String operation = ready
                        ? "pointer_ready"
                        : released ? "pointer_released" : "pointer_lost";
                try {
                    DesktopAutomationEventJournal.record(
                            "input",
                            operation,
                            ready || released,
                            "display=" + mInputDisplayId,
                            new org.json.JSONObject()
                                    .put("displayId", mInputDisplayId)
                                    .put("pointerReady", ready)
                                    .put("expectedRelease", released));
                } catch (org.json.JSONException ignored) {
                    DesktopAutomationEventJournal.record(
                            "input",
                            operation,
                            ready || released,
                            "display=" + mInputDisplayId);
                }
            }
            mHardwareKeyboardChanged.run();
            mEdgeCrossing.reconcile();
        }
    }

    private void updateInputBridges() {
        final int previous = mInputDisplayId;
        mInputDisplayId = mTarget.requestedDisplay();
        final int target = ShellAccess.isReady() ? mTarget.readyTarget() : Display.INVALID_DISPLAY;
        if (previous != mInputDisplayId) {
            mPointerReleaseExpected = true;
            PhoneTouchpadController.release(previous);
        }
        mInputSession.reconcile(target, target >= 0 && mTarget.desktopShortcuts());
    }

    private void refreshInputSources() {
        if (!mDestroyed && mTarget.readyTarget() >= 0 && ShellAccess.isReady()) {
            mInputSession.refreshDevices();
        }
    }

    private boolean controlsExternalDisplay() {
        return mInputDisplayId > Display.DEFAULT_DISPLAY;
    }

    private void updateShowImeOverride() {
        final boolean shouldBeActive = controlsExternalDisplay()
                && ShellAccess.isReady();
        if (shouldBeActive == mShowImeOverrideActive) {
            return;
        }
        if (!shouldBeActive) {
            restoreShowImeOverride();
            return;
        }
        try {
            final String previous = ShellAccess.run(
                    SETTINGS + " get secure "
                            + SHOW_IME_WITH_HARD_KEYBOARD).trim();
            ShellAccess.run(
                    SETTINGS + " put secure "
                            + SHOW_IME_WITH_HARD_KEYBOARD + " 1");
            mPreviousShowImeWithHardKeyboard =
                    "0".equals(previous) || "1".equals(previous)
                            ? previous : null;
            mShowImeOverrideActive = true;
            Log.i(TAG,
                    "software keyboard enabled for external display");
        } catch (IOException error) {
            Log.w(TAG,
                    "could not enable phone keyboard policy", error);
            CompatibilityDiagnostics.record(
                    "INPUT-IME-001",
                    "Could not enable the on-screen keyboard with hardware input",
                    error.getMessage(),
                    error);
        }
    }

    private void restoreShowImeOverride() {
        if (!mShowImeOverrideActive) {
            return;
        }
        try {
            final String command =
                    mPreviousShowImeWithHardKeyboard == null
                            ? SETTINGS + " delete secure "
                                    + SHOW_IME_WITH_HARD_KEYBOARD
                            : SETTINGS + " put secure "
                                    + SHOW_IME_WITH_HARD_KEYBOARD + " "
                                    + mPreviousShowImeWithHardKeyboard;
            ShellAccess.run(command);
            mShowImeOverrideActive = false;
            mPreviousShowImeWithHardKeyboard = null;
            Log.i(TAG, "software keyboard policy restored");
        } catch (IOException error) {
            Log.w(TAG,
                    "could not restore phone keyboard policy", error);
            CompatibilityDiagnostics.record(
                    "INPUT-IME-002",
                    "Could not restore the on-screen keyboard policy",
                    error.getMessage(),
                    error);
        }
    }


    private void logInputState() {
        mInputDevices.logState(TAG);
    }

}
