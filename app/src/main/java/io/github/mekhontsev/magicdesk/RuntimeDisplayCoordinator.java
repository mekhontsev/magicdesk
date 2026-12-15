package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;

final class RuntimeDisplayCoordinator implements DisplayManager.DisplayListener {
    interface Listener {
        void onDisplayStateChanged(int displayId, boolean displayRemoved);
    }

    private final DisplayManager mDisplayManager;
    private final Handler mHandler;
    private final Listener mListener;
    private final ExternalDisplayActions mActions;
    private boolean mStarted;

    RuntimeDisplayCoordinator(
            final Context context,
            final Handler handler,
            final Listener listener) {
        mDisplayManager = context.getSystemService(DisplayManager.class);
        mHandler = handler;
        mListener = listener;
        mActions = new ExternalDisplayActions(context, handler);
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
            try { mDisplayManager.unregisterDisplayListener(this); }
            finally { mActions.stop(); }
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
        mListener.onDisplayStateChanged(displayId, false);
        mActions.added(displayId);
    }

    @Override
    public void onDisplayRemoved(final int displayId) {
        if (!mStarted) return;
        record("removed", displayId);
        mActions.removed(displayId);
        SecondaryDisplayWindowing.onDisplayRemoved(displayId);
        mListener.onDisplayStateChanged(displayId, true);
    }

    @Override
    public void onDisplayChanged(final int displayId) {
        if (!mStarted) return;
        record("changed", displayId);
        mListener.onDisplayStateChanged(displayId, false);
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
