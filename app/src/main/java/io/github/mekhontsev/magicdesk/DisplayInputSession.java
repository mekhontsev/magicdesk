package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Handler;
import android.view.Display;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Serializes route ownership; physical input never passes through this process. */
final class DisplayInputSession {
    private final Handler mHandler;
    private final java.util.concurrent.Executor mReplies;
    private final Runnable mChanged;
    private final Runnable mKeyboardFailure;
    private final DesktopMouseBridge mMouse;
    private final RoutedKeyboard mKeyboard = new RoutedKeyboard(SystemSettingSwitch.keyboard());
    private final ExecutorService mWorker = Executors.newSingleThreadExecutor(r -> {
        final Thread thread = new Thread(r, "MagicDeskInputSession");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean mRefreshQueued = new AtomicBoolean();
    private volatile int mRequestedDisplay = Display.INVALID_DISPLAY;
    private volatile int mReadyDisplay = Display.INVALID_DISPLAY;
    private volatile long mGeneration;
    private ShellInputRoutingHandle mRouting;
    private boolean mDestroyed;
    private boolean mDesktopShortcuts;
    private volatile boolean mTransitioning;
    private volatile String mError = "";
    private volatile KeyboardPlacement mKeyboardPlacement = KeyboardPlacement.INACTIVE;
    private volatile boolean mKeyboardOnAppDisplay;

    DisplayInputSession(final Context context, final Handler handler, final Runnable changed,
            final Runnable keyboardFailure) {
        mHandler = handler;
        mReplies = context.getMainExecutor();
        mChanged = changed;
        mKeyboardFailure = keyboardFailure;
        mMouse = new DesktopMouseBridge(context, () -> mHandler.post(changed));
    }

    void reconcile(final int displayId, final boolean desktopShortcuts) {
        if (mDestroyed || mRequestedDisplay == displayId
                && mDesktopShortcuts == desktopShortcuts) {
            return;
        }
        mRequestedDisplay = displayId;
        mDesktopShortcuts = desktopShortcuts;
        final long generation = nextGeneration();
        mTransitioning = true;
        mError = "";
        mReadyDisplay = Display.INVALID_DISPLAY;
        DesktopShortcutService.setTargetDisplay(Display.INVALID_DISPLAY);
        mWorker.execute(() -> {
            try {
                if (!release() || mGeneration != generation || displayId < 0) {
                    return;
                }
                InputSessionDiagnostics.noteAttempt(displayId);
                mRouting = ShellAccess.openInputRouting(displayId, true);
                if (mGeneration != generation) {
                    release();
                    return;
                }
                mReadyDisplay = displayId;
                InputSessionDiagnostics.noteReady();
                if (displayId > Display.DEFAULT_DISPLAY) {
                    mMouse.start();
                }
                applyKeyboardPlacement(generation);
                mHandler.post(() -> {
                    if (mGeneration == generation && mReadyDisplay == displayId) {
                        DesktopShortcutService.setTargetDisplay(displayId, desktopShortcuts);
                        mChanged.run();
                    }
                });
            } catch (IOException error) {
                report("INPUT-ROUTING-001", "Could not establish display input", error);
                release();
            } finally {
                if (mGeneration == generation) {
                    mTransitioning = false;
                    mHandler.post(mChanged);
                }
            }
        });
    }

    void retryFailedSelection() {
        if (mDestroyed || mTransitioning || mRequestedDisplay < 0
                || isRoutingReady(mRequestedDisplay)) return;
        final int displayId = mRequestedDisplay;
        mRequestedDisplay = Display.INVALID_DISPLAY;
        reconcile(displayId, mDesktopShortcuts);
    }

    void setKeyboardOnAppDisplay(final boolean enabled, final Runnable completion) {
        if (mDestroyed) {
            if (completion != null) completion.run();
            return;
        }
        if (mKeyboardOnAppDisplay == enabled && completion == null) return;
        mKeyboardOnAppDisplay = enabled;
        final long generation = mGeneration;
        // Serialize with acquisition and release without restarting pointer or
        // shortcut ownership. Rapid toggles apply the latest preference.
        mWorker.execute(() -> {
            try {
                applyKeyboardPlacement(generation);
            } finally {
                mHandler.post(() -> { if (mGeneration == generation) mChanged.run(); });
                if (completion != null) mReplies.execute(completion);
            }
        });
    }

    // Serialize invalidation with publication only. Never hold this lock across Binder calls.
    private synchronized long nextGeneration() {
        mKeyboardPlacement = KeyboardPlacement.INACTIVE;
        return ++mGeneration;
    }

    private void applyKeyboardPlacement(final long generation) {
        if (mGeneration != generation || mRouting == null
                || mRouting.displayId() != mRequestedDisplay || mRouting.displayId() <= Display.DEFAULT_DISPLAY) return;
        final int displayId = mRouting.displayId();
        final boolean onAppDisplay = mKeyboardOnAppDisplay;
        final KeyboardPlacement.Policy requested = KeyboardPlacement.Policy.request(onAppDisplay);
        KeyboardPlacement result;
        IOException failure = null;
        try {
            int observed = mRouting.setKeyboardPlacement(onAppDisplay);
            result = new KeyboardPlacement(displayId, requested, observed, "");
        } catch (IOException error) {
            failure = error;
            result = new KeyboardPlacement(displayId, requested, null, ShellAccess.usefulMessage(error));
        }
        synchronized (this) {
            if (mGeneration != generation || onAppDisplay != mKeyboardOnAppDisplay
                    || result.equals(mKeyboardPlacement)) return;
            mKeyboardPlacement = result;
        }
        if (failure == null) return;
        CompatibilityDiagnostics.record("INPUT-IME-001", "Could not change keyboard placement",
                "display=" + displayId + " requested=" + requested + ": " + result.error(), failure);
        final KeyboardPlacement warning = result;
        mHandler.post(() -> {
            if (mKeyboardPlacement == warning && mKeyboardOnAppDisplay == onAppDisplay) mKeyboardFailure.run();
        });
    }

    void refreshDevices() {
        if (mDestroyed || mRequestedDisplay < 0
                || !mRefreshQueued.compareAndSet(false, true)) {
            return;
        }
        mWorker.execute(() -> {
            mRefreshQueued.set(false);
            if (mRouting == null || mRequestedDisplay != mRouting.displayId()) {
                return;
            }
            final long generation = mGeneration;
            try {
                mRouting.refresh();
                if (mGeneration != generation) return;
                mError = "";
                mReadyDisplay = mRouting.displayId();
            } catch (IOException error) {
                if (mGeneration != generation) return;
                mReadyDisplay = Display.INVALID_DISPLAY;
                releaseKeyboard();
                InputSessionDiagnostics.noteSourceRefreshFailure(error);
                report("INPUT-ROUTING-002", "Could not refresh display input routes", error);
            }
            mHandler.post(() -> {
                if (mGeneration == generation) {
                    DesktopShortcutService.setTargetDisplay(mReadyDisplay, mDesktopShortcuts);
                    mChanged.run();
                }
            });
        });
    }

    void showKeyboard(final int displayId, final TaskRepository.ActionCallback completion) {
        if (mDestroyed || !isRoutingReady(displayId) || mTransitioning) {
            completion.onComplete(new TaskRepository.ActionResult(false, "display input is not ready"));
            return;
        }
        final long generation = mGeneration;
        final boolean withKeyboard = displayId > Display.DEFAULT_DISPLAY && RuntimeInputCoordinator.hasPhysicalKeyboard();
        mWorker.execute(() -> {
            TaskRepository.ActionResult result;
            try {
                mKeyboard.show(withKeyboard, () -> generation == mGeneration && isRoutingReady(displayId)
                        && mRouting != null && mRouting.displayId() == displayId, () -> mRouting.requestKeyboard());
                result = new TaskRepository.ActionResult(true, "keyboard show requested");
            } catch (IOException | RuntimeException error) {
                result = new TaskRepository.ActionResult(false, ShellAccess.usefulMessage(error));
            }
            final TaskRepository.ActionResult completed = result;
            mReplies.execute(() -> completion.onComplete(completed));
        });
    }

    void hardwareKeyboardRemoved() {
        if (!mDestroyed) mWorker.execute(this::releaseKeyboard);
    }

    private void releaseKeyboard() {
        try {
            mKeyboard.release();
        } catch (IOException | RuntimeException error) {
            CompatibilityDiagnostics.record("INPUT-IME-002", "Could not restore the on-screen keyboard policy",
                    ShellAccess.usefulMessage(error), error);
        }
    }

    void stop(final java.util.function.Consumer<Boolean> completion) {
        mError = "";
        mRequestedDisplay = Display.INVALID_DISPLAY;
        final long generation = nextGeneration();
        mTransitioning = true;
        mReadyDisplay = Display.INVALID_DISPLAY;
        DesktopShortcutService.setTargetDisplay(Display.INVALID_DISPLAY);
        // Queue behind an in-flight acquisition. Never block the Activity thread,
        // and never remove a display before this ownership boundary has completed.
        mWorker.execute(() -> {
            final boolean released = release();
            if (mGeneration == generation) { mTransitioning = false; }
            mReplies.execute(() -> completion.accept(released));
            mHandler.post(mChanged);
        });
    }

    void destroy() {
        if (!mDestroyed) {
            stop(ignored -> {});
            mDestroyed = true;
            mWorker.shutdown();
        }
    }

    boolean isRoutingReady(final int displayId) {
        return displayId >= 0 && mRequestedDisplay == displayId && mReadyDisplay == displayId;
    }

    boolean isPointerReady(final int displayId) {
        return displayId > Display.DEFAULT_DISPLAY && isRoutingReady(displayId) && mMouse.isReady();
    }

    int readyDisplay() { return mReadyDisplay; }
    boolean transitioning() { return mTransitioning; }
    String error() { return mError; }
    KeyboardPlacement keyboardPlacement() { return mKeyboardPlacement; }

    boolean movePointer(final float x, final float y) { return mMouse.movePointer(x, y); }
    boolean clickPointer(final int button) { return mMouse.clickPointer(button); }
    boolean setPrimaryButtonPressed(final boolean pressed) { return mMouse.setPrimaryButtonPressed(pressed); }
    boolean scrollPointer(final float amount) { return mMouse.scrollPointer(amount); }

    DesktopInputDiagnostics.BridgeSnapshot captureMouseDiagnostics() {
        return mMouse.captureDiagnostics();
    }

    private boolean release() {
        mReadyDisplay = Display.INVALID_DISPLAY;
        releaseKeyboard();
        boolean released = true;
        try {
            mMouse.stop();
        } catch (RuntimeException error) {
            released = false;
            report("INPUT-ROUTING-003", "Could not release desktop pointer", error);
        }
        try {
            if (mRouting != null) {
                mRouting.close();
                mRouting = null;
            } else if (ShellAccess.isReady()) {
                ShellAccess.cleanupInputRouting();
            }
        } catch (IOException | RuntimeException error) {
            released = false;
            report("INPUT-ROUTING-003", "Could not restore input routes", error);
        }
        mHandler.post(mChanged);
        return released;
    }

    private void report(final String code, final String title, final Exception error) {
        mError = ShellAccess.usefulMessage(error);
        InputSessionDiagnostics.noteFailure(error);
        CompatibilityDiagnostics.record(code, title, error.getMessage(), error);
    }
}
