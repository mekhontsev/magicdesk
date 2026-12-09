package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;

final class RuntimeDisplayCoordinator implements DisplayManager.DisplayListener {
    interface Listener {
        void onDisplayStateChanged(int displayId, Change change);
    }

    enum Change { ADDED, CHANGED, REMOVED }

    private final DisplayManager mDisplayManager;
    private final Handler mHandler;
    private final Listener mListener;
    private boolean mStarted;

    RuntimeDisplayCoordinator(
            final Context context,
            final Handler handler,
            final Listener listener) {
        mDisplayManager = context.getSystemService(DisplayManager.class);
        mHandler = handler;
        mListener = listener;
    }

    void start() {
        if (mDisplayManager != null && !mStarted) {
            mDisplayManager.registerDisplayListener(this, mHandler);
            mStarted = true;
        }
    }

    void stop() {
        if (mStarted) {
            mStarted = false;
            mDisplayManager.unregisterDisplayListener(this);
        }
    }

    boolean hasDisplay(final int displayId) {
        return displayId >= 0
                && mDisplayManager != null
                && mDisplayManager.getDisplay(displayId) != null;
    }

    @Override
    public void onDisplayAdded(final int displayId) {
        if (!mStarted) return;
        record("added", displayId);
        SecondaryDisplayWindowing.recoverPending();
        mListener.onDisplayStateChanged(displayId, Change.ADDED);
    }

    @Override
    public void onDisplayRemoved(final int displayId) {
        if (!mStarted) return;
        record("removed", displayId);
        SecondaryDisplayWindowing.onDisplayRemoved(displayId);
        mListener.onDisplayStateChanged(displayId, Change.REMOVED);
    }

    @Override
    public void onDisplayChanged(final int displayId) {
        if (!mStarted) return;
        record("changed", displayId);
        mListener.onDisplayStateChanged(displayId, Change.CHANGED);
    }

    private static void record(final String operation, final int displayId) {
        try {
            DesktopAutomationEventJournal.record(
                    "display",
                    operation,
                    true,
                    "display=" + displayId,
                    new org.json.JSONObject().put("displayId", displayId));
        } catch (org.json.JSONException ignored) {
            DesktopAutomationEventJournal.record(
                    "display", operation, true, "display=" + displayId);
        }
    }
}
