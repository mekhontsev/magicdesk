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
    private final java.util.function.Consumer<String> mKeyboardFailure;
    private final DesktopMouseBridge mMouse;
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
    private volatile String mKeyboardError = "";
    private volatile boolean mKeyboardOnAppDisplay;
    // Edge crossing places the shared cursor with the phone pointer on every target.
    private volatile boolean mPointerHelper;
    // True after an in-place retarget: the session keeps its original shortcut lease.
    private boolean mRetargeted;

    DisplayInputSession(final Context context, final Handler handler, final Runnable changed,
            final java.util.function.Consumer<String> keyboardFailure) {
        mHandler = handler;
        mReplies = context.getMainExecutor();
        mChanged = changed;
        mKeyboardFailure = keyboardFailure;
        mMouse = new DesktopMouseBridge(context, () -> mHandler.post(changed));
    }

    void reconcile(final int displayId, final boolean desktopShortcuts) {
        if (mDestroyed) return;
        if (mRequestedDisplay == displayId && (mDesktopShortcuts == desktopShortcuts
                || mRetargeted && mDesktopShortcuts && displayId >= 0)) {
            // A crossed session keeps its shortcut lease; only the target's mode changes.
            if (mReadyDisplay == displayId) DesktopShortcutService.setTargetDisplay(displayId, desktopShortcuts);
            return;
        }
        mRetargeted = false;
        mRequestedDisplay = displayId;
        mDesktopShortcuts = desktopShortcuts;
        final long generation = ++mGeneration;
        mTransitioning = true;
        mError = "";
        mKeyboardError = "";
        mReadyDisplay = Display.INVALID_DISPLAY;
        DesktopShortcutService.setTargetDisplay(Display.INVALID_DISPLAY);
        mWorker.execute(() -> {
            try {
                if (!release() || mGeneration != generation || displayId < 0) {
                    return;
                }
                InputSessionDiagnostics.noteAttempt(displayId);
                mRouting = ShellAccess.openInputRouting(displayId, true,
                        MagicDeskSettings.load().retainShortcutFilter);
                if (mGeneration != generation) {
                    release();
                    return;
                }
                mReadyDisplay = displayId;
                InputSessionDiagnostics.noteReady();
                if (displayId > Display.DEFAULT_DISPLAY || mPointerHelper) {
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

    /**
     * Moves an established route to another display without releasing it, so shortcut
     * ownership (and its overlays) survives the move. Falls back to a full acquisition
     * when the in-place move fails.
     */
    void retarget(final int displayId, final boolean shortcutMode, final Runnable ready) {
        if (mDestroyed || displayId < 0 || mRouting == null || mTransitioning
                || mReadyDisplay != mRequestedDisplay) {
            reconcile(displayId, shortcutMode);
            return;
        }
        if (displayId == mRequestedDisplay) {
            ready.run();
            return;
        }
        final boolean shortcutLease = mDesktopShortcuts;
        mRequestedDisplay = displayId;
        mRetargeted = true;
        final long generation = ++mGeneration;
        mTransitioning = true;
        mError = "";
        mReadyDisplay = Display.INVALID_DISPLAY;
        mWorker.execute(() -> {
            boolean moved = false;
            try {
                if (mGeneration != generation || mRouting == null) return;
                mRouting.retarget(displayId);
                if (mGeneration != generation) return;
                mReadyDisplay = displayId;
                moved = true;
                mMouse.start();
                applyKeyboardPlacement(generation);
            } catch (IOException error) {
                report("INPUT-ROUTING-004", "Could not move display input", error);
            } finally {
                final boolean completed = moved;
                if (mGeneration == generation) mTransitioning = false;
                mHandler.post(() -> {
                    if (mGeneration != generation) return;
                    if (!completed) {
                        // Keep the request, reacquire from scratch.
                        mRequestedDisplay = Display.INVALID_DISPLAY;
                        mRetargeted = false;
                        reconcile(displayId, shortcutMode && shortcutLease);
                        return;
                    }
                    DesktopShortcutService.setTargetDisplay(displayId, shortcutMode);
                    mChanged.run();
                    ready.run();
                });
            }
        });
    }

    void setPointerHelper(final boolean enabled) {
        if (mPointerHelper == enabled || mDestroyed) return;
        mPointerHelper = enabled;
        final long generation = mGeneration;
        mWorker.execute(() -> {
            if (mGeneration != generation || mRouting == null || mReadyDisplay < 0) return;
            if (enabled) mMouse.start();
            else if (mReadyDisplay == Display.DEFAULT_DISPLAY) mMouse.stop();
        });
    }

    /** Relative motion of the shared cursor through the phone pointer, on any routed target. */
    boolean nudgePointer(final float dx, final float dy) {
        return mReadyDisplay >= 0 && mMouse.isReady() && mMouse.movePointer(dx, dy);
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

    private void applyKeyboardPlacement(final long generation) {
        if (mGeneration != generation || mRouting == null
                || mRouting.displayId() != mRequestedDisplay) return;
        try {
            mRouting.setKeyboardPlacement(mKeyboardOnAppDisplay);
            if (mGeneration == generation) mKeyboardError = "";
        } catch (IOException error) {
            if (mGeneration != generation) return;
            final String message = ShellAccess.usefulMessage(error);
            mKeyboardError = message;
            CompatibilityDiagnostics.record("INPUT-IME-001",
                    "Could not change keyboard placement", message, error);
            // IME placement is optional; keep the acquired physical routes and pointer.
            mHandler.post(() -> {
                if (mGeneration == generation && mKeyboardError.equals(message)) {
                    mKeyboardFailure.accept(message);
                }
            });
        }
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
                mError = "";
                if (mGeneration == generation) mReadyDisplay = mRouting.displayId();
            } catch (IOException error) {
                if (mGeneration == generation) mReadyDisplay = Display.INVALID_DISPLAY;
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
        mWorker.execute(() -> {
            TaskRepository.ActionResult result;
            try {
                if (generation != mGeneration || mRouting == null || mRouting.displayId() != displayId)
                    throw new IOException("keyboard request was superseded");
                mRouting.requestKeyboard();
                result = new TaskRepository.ActionResult(true, "keyboard show requested");
            } catch (IOException | RuntimeException error) {
                result = new TaskRepository.ActionResult(false, ShellAccess.usefulMessage(error));
            }
            final TaskRepository.ActionResult completed = result;
            mReplies.execute(() -> completion.onComplete(completed));
        });
    }

    void stop(final java.util.function.Consumer<Boolean> completion) {
        mError = "";
        mKeyboardError = "";
        mRequestedDisplay = Display.INVALID_DISPLAY;
        final long generation = ++mGeneration;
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
    String keyboardPlacementError() { return mKeyboardError; }

    boolean movePointer(final float x, final float y) { return mMouse.movePointer(x, y); }
    boolean clickPointer(final int button) { return mMouse.clickPointer(button); }
    boolean setPrimaryButtonPressed(final boolean pressed) { return mMouse.setPrimaryButtonPressed(pressed); }
    boolean scrollPointer(final float amount) { return mMouse.scrollPointer(amount); }

    DesktopInputDiagnostics.BridgeSnapshot captureMouseDiagnostics() {
        return mMouse.captureDiagnostics();
    }

    private boolean release() {
        mReadyDisplay = Display.INVALID_DISPLAY;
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
