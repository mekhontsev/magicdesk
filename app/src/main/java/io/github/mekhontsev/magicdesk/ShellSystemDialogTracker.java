package io.github.mekhontsev.magicdesk;

import android.view.Display;

/**
 * Emits display-scoped changes of one transient system layer: a focused
 * system-owned dialog, or the keyguard and notification shade.
 */
final class ShellSystemDialogTracker {
    interface Listener {
        void onVisibilityChanged(int displayId, boolean visible);
    }

    /** Reads the tracked layer from an available snapshot. */
    interface Signal {
        boolean shown(FrameworkInputWindowState.Snapshot snapshot, int displayId);
    }

    private final Listener mListener;
    private final Signal mSignal;

    private int mDisplayId = Display.INVALID_DISPLAY;
    private boolean mVisible;
    private boolean mReported;

    ShellSystemDialogTracker(
            final ShellSystemDialogPolicy policy,
            final Listener listener) {
        this(requirePolicy(policy), listener);
    }

    private ShellSystemDialogTracker(final Signal signal, final Listener listener) {
        mSignal = signal;
        mListener = listener;
    }

    /** Tracks the keyguard and an opened notification shade, which cover the whole display. */
    static ShellSystemDialogTracker systemShade(final Listener listener) {
        return new ShellSystemDialogTracker(
                FrameworkInputWindowState.Snapshot::systemShadeShown, listener);
    }

    private static Signal requirePolicy(final ShellSystemDialogPolicy policy) {
        if (policy == null) {
            throw new IllegalArgumentException("missing system-dialog policy");
        }
        return (snapshot, displayId) ->
                policy.isSystemDialog(snapshot.focusedWindow(displayId));
    }

    void configure(
            final int displayId,
            final FrameworkInputWindowState.Snapshot snapshot) {
        final int previousDisplayId;
        final boolean clearPrevious;
        synchronized (this) {
            previousDisplayId = mDisplayId;
            clearPrevious = mReported && mVisible
                    && previousDisplayId != displayId;
            mDisplayId = displayId >= 0
                    ? displayId : Display.INVALID_DISPLAY;
            mReported = false;
            mVisible = false;
        }
        if (clearPrevious) {
            report(previousDisplayId, false);
        }
        update(snapshot, true);
    }

    void onInputWindowsChanged(
            final FrameworkInputWindowState.Snapshot snapshot) {
        update(snapshot, false);
    }

    private void update(
            final FrameworkInputWindowState.Snapshot snapshot,
            final boolean force) {
        final int displayId;
        final boolean visible;
        synchronized (this) {
            displayId = mDisplayId;
            if (displayId == Display.INVALID_DISPLAY) {
                return;
            }
            visible = snapshot != null
                    && snapshot.available
                    && mSignal.shown(snapshot, displayId);
            if (!force && mReported && visible == mVisible) {
                return;
            }
            mVisible = visible;
            mReported = true;
        }
        report(displayId, visible);
    }

    private void report(final int displayId, final boolean visible) {
        if (mListener != null) {
            mListener.onVisibilityChanged(displayId, visible);
        }
    }
}
