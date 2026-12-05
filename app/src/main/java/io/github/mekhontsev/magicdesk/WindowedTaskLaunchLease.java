package io.github.mekhontsev.magicdesk;

/** Owns transient input and windowing state for one window launch operation. */
final class WindowedTaskLaunchLease implements AutoCloseable {
    private final boolean mRestoreTouchpad;
    private final java.io.Closeable mTouchpadScope;
    private final int mDisplayId;
    private int mStartupTaskId = -1;
    private boolean mClosed;

    private WindowedTaskLaunchLease(final int displayId, final boolean restoreTouchpad) {
        mDisplayId = displayId;
        mRestoreTouchpad = restoreTouchpad;
        mTouchpadScope = restoreTouchpad ? MagicDeskRuntime.preservePhoneTouchpad(displayId) : null;
    }

    static WindowedTaskLaunchLease acquire(final int displayId) {
        return new WindowedTaskLaunchLease(
                displayId, displayId == MagicDeskRuntime.inputDisplayId()
                        && DesktopOperations.isTouchpadVisible());
    }

    void protectStartupTask(final int taskId) {
        if (taskId < 0 || mClosed || mStartupTaskId == taskId) {
            return;
        }
        mStartupTaskId = taskId;
        // Once a task id exists, the task runtime owns startup protection.
        // Closing this operation lease must not race the app's first frame.
        MagicDeskRuntime.beginExplicitWindowedLaunch(mDisplayId, taskId);
    }

    void noteFreeformTask(final int taskId) {
        if (taskId >= 0 && !mClosed && taskId != mStartupTaskId) {
            MagicDeskRuntime.noteManualFreeformTransition(mDisplayId, taskId);
        }
    }

    @Override
    public void close() {
        if (mClosed) {
            return;
        }
        mClosed = true;
        try {
            if (mTouchpadScope != null) mTouchpadScope.close();
        } catch (java.io.IOException error) {
            android.util.Log.w("MagicDeskTouchpad", "failed to release task observer preservation", error);
        }
        if (mRestoreTouchpad) DesktopOperations.restoreTouchpadIfMissing(mDisplayId);
    }
}
