package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;

import java.lang.ref.WeakReference;

/** Owns preparation and execution independently of the diagnostics Activity. */
final class DesktopSelfTestLauncher {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static DesktopSelfTestLauncher sActive;

    private final Context mContext;
    private final long mRunId;
    private final int mResultTaskId;
    private final DesktopSelfTestTarget mTarget;
    private final DesktopDisplayOutput.Kind mDisplayKind;
    private final DesktopSelfTestExecutionPolicy mPolicy;
    private WeakReference<Activity> mActivity;
    private DisplayManager mDisplayManager;
    private DisplayManager.DisplayListener mWirelessListener;
    private boolean mWirelessProbePending;
    private boolean mWirelessProbeDirty;
    private boolean mWirelessPickerRequested;
    private boolean mFinishingPreparation;

    private DesktopSelfTestLauncher(final Activity activity, final long runId,
            final DesktopSelfTestTarget target, final DesktopDisplayOutput.Kind kind,
            final DesktopSelfTestExecutionPolicy policy) {
        mContext = activity.getApplicationContext();
        mResultTaskId = activity.getTaskId();
        mActivity = new WeakReference<>(activity);
        mRunId = runId;
        mTarget = target;
        mDisplayKind = kind;
        mPolicy = policy;
    }

    static void attach(final Activity activity) {
        if (sActive != null && activity.getTaskId() == sActive.mResultTaskId) {
            sActive.mActivity = new WeakReference<>(activity);
        }
    }

    static boolean start(final Activity activity, final DesktopSelfTestTarget target,
            final DesktopDisplayOutput.Kind kind, final DesktopSelfTestExecutionPolicy policy,
            final long requestedRunId, final DesktopEngine defaultEngine) {
        if (sActive != null || DesktopSelfTestController.isRunning()) {
            return false;
        }
        // An accepted automation run already owns its engine; the Activity cannot replace it.
        final long runId = requestedRunId > 0L ? requestedRunId : DesktopSelfTestRunState.beginRequest(
                (kind == null ? target.name() : kind.name()).toLowerCase(java.util.Locale.ROOT),
                defaultEngine, policy, System.currentTimeMillis());
        if (!DesktopSelfTestRunState.isStarting(runId)) {
            return false;
        }
        final DesktopSelfTestLauncher launcher =
                new DesktopSelfTestLauncher(activity, runId, target, kind, policy);
        sActive = launcher;
        DesktopSelfTestRunState.registerPreparationCancellationHandler(
                runId, () -> MAIN.post(() -> launcher.finishPreparation(
                        true, "cancelled during preparation")));
        MAIN.post(launcher::prepare);
        return true;
    }

    private boolean preparing() {
        return sActive == this && !mFinishingPreparation
                && DesktopSelfTestRunState.isStarting(mRunId)
                && !DesktopSelfTestRunState.snapshot().cancellationRequested;
    }

    private void prepare() {
        if (!preparing()) {
            return;
        }
        final var engine = DesktopSelfTestRunState.snapshot().engine;
        final String issue = AutomationDeviceState.capture(mContext).selfTestUnavailableReason(engine);
        if (issue != null) {
            finishPreparation(false, issue);
            return;
        }
        if (!DesktopEngine.workspaceIds().isEmpty()) {
            // A rejected launch must not close a user's existing session.
            completePreparation(false, "close the active desktop first");
            return;
        }
        if (engine == DesktopEngine.SYSTEM) DesktopSelfTestHostObserver.begin(mRunId);
        if (mTarget == DesktopSelfTestTarget.SIMULATED) {
            run(null);
        } else if (mTarget == DesktopSelfTestTarget.PHONE) {
            run(DesktopDisplayTarget.phone());
        } else {
            probeExternal();
        }
    }

    private void probeExternal() {
        if (mDisplayKind == DesktopDisplayOutput.Kind.WIRELESS) {
            awaitWireless();
            return;
        }
        new Thread(() -> {
            final int wired;
            try {
                wired = ExternalDisplayController.findExternalDisplayId();
            } catch (java.io.IOException error) {
                MAIN.post(() -> finishPreparation(false, error.getMessage()));
                return;
            }
            MAIN.post(() -> {
                if (!preparing()) {
                    return;
                }
                if (wired > 0) {
                    run(DesktopDisplayTarget.wired(wired));
                } else if (mDisplayKind == DesktopDisplayOutput.Kind.WIRED) {
                    finishPreparation(false, "connected wired display is unavailable");
                } else {
                    awaitWireless();
                }
            });
        }, "MagicDeskSelfTestDisplayProbe").start();
    }

    private void awaitWireless() {
        mDisplayManager = mContext.getSystemService(DisplayManager.class);
        if (mDisplayManager == null) {
            finishPreparation(false, "display service is unavailable");
            return;
        }
        mWirelessListener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(final int id) { probeWireless(); }
            @Override public void onDisplayChanged(final int id) { probeWireless(); }
            @Override public void onDisplayRemoved(final int id) { probeWireless(); }
        };
        mDisplayManager.registerDisplayListener(mWirelessListener, MAIN);
        DesktopSelfTestRunState.stage(
                mRunId, "PREPARE", "Waiting for a wireless display");
        probeWireless();
    }

    private void probeWireless() {
        if (!preparing() || mWirelessListener == null) {
            return;
        }
        if (mWirelessProbePending) {
            mWirelessProbeDirty = true;
            return;
        }
        mWirelessProbePending = true;
        new Thread(() -> {
            final int displayId;
            try {
                displayId = ExternalDisplayController.findWirelessDisplayId();
            } catch (java.io.IOException error) {
                MAIN.post(() -> {
                    mWirelessProbePending = false;
                    if (preparing() && mWirelessListener != null) finishPreparation(false, error.getMessage());
                });
                return;
            }
            MAIN.post(() -> {
                mWirelessProbePending = false;
                if (!preparing() || mWirelessListener == null) {
                    return;
                }
                // A callback invalidated this in-flight snapshot. Resample once for the burst.
                if (mWirelessProbeDirty) {
                    mWirelessProbeDirty = false;
                    probeWireless();
                } else if (displayId > 0) {
                    showWireless(displayId);
                } else if (!mWirelessPickerRequested) {
                    mWirelessPickerRequested = true;
                    final Activity activity = mActivity.get();
                    if (activity == null || activity.isFinishing() || activity.isDestroyed()
                            || !PlatformDrivers.current().projection().openWirelessConnectionUi(activity)) {
                        finishPreparation(false, "wireless connection UI is unavailable");
                    }
                }
            });
        }, "MagicDeskSelfTestWirelessProbe").start();
    }

    private void showWireless(final int displayId) {
        stopWirelessObservation();
        run(DesktopDisplayTarget.wireless(displayId));
    }
    private void run(final DesktopDisplayTarget displayTarget) {
        if (!preparing()) {
            return;
        }
        stopWirelessObservation();
        DesktopSelfTestRunState.clearPreparationCancellationHandler(mRunId);
        new Thread(() -> {
            try {
                DesktopSelfTestController.run(mContext, mTarget, mResultTaskId, mPolicy, mRunId,
                        displayTarget);
            } finally {
                MAIN.post(() -> {
                    if (sActive == this) {
                        sActive = null;
                    }
                    // Cleanup has verified the real HOME/Control destination.
                    // Only now may the harness bring its report back.
                    if (mTarget != DesktopSelfTestTarget.PHONE) {
                        DiagnosticsActivity.showResults(mContext, mRunId);
                    }
                });
            }
        }, "MagicDeskDesktopSelfTest").start();
    }

    private void finishPreparation(final boolean cancelled, final String detail) {
        if (sActive != this || mFinishingPreparation
                || !DesktopSelfTestRunState.isStarting(mRunId)) {
            return;
        }
        mFinishingPreparation = true;
        completePreparation(cancelled, detail);
    }

    private void completePreparation(final boolean cancelled, final String detail) {
        DesktopSelfTestRunState.clearPreparationCancellationHandler(mRunId);
        stopWirelessObservation();
        DesktopSelfTestHostObserver.cancel();
        if (sActive == this) {
            sActive = null;
        }
        DesktopSelfTestRunState.complete(mRunId, cancelled, cancelled,
                System.currentTimeMillis(), detail,
                DesktopSelfTestResult.lastModifiedMillis(mContext));
    }

    private void stopWirelessObservation() {
        if (mDisplayManager != null && mWirelessListener != null) {
            mDisplayManager.unregisterDisplayListener(mWirelessListener);
        }
        mWirelessListener = null;
        mDisplayManager = null;
    }
}
