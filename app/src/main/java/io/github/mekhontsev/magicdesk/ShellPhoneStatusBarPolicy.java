package io.github.mekhontsev.magicdesk;

import android.os.Binder;
import android.os.IBinder;
import android.util.Log;
import android.view.Display;

/**
 * Leaves the phone Desktop's tray as its only status surface while that tray is shown.
 *
 * <p>Hiding status bars from the Desktop window only lasts while that window controls
 * system bars; a focused application window shows them again and changes the work area.
 * A SystemUI disable record instead empties the bar for every window. Its insets, shade
 * expansion and privacy indicators are unchanged. The record belongs to a Binder token
 * of this privileged process, so SystemUI also restores the bar if the process dies.
 * When fullscreen policy conceals the tray, SystemUI's clock and indicators return.
 */
final class ShellPhoneStatusBarPolicy implements AutoCloseable {
    interface Backend {
        void hideTrayContent() throws ReflectiveOperationException;

        void restore() throws ReflectiveOperationException;
    }

    interface ErrorListener {
        void onError(String message);
    }

    private static final String TAG = "MagicDeskTasks";

    private final Backend mBackend;
    private final ErrorListener mErrorListener;
    private boolean mPhoneDesktop;
    private boolean mTrayVisible = true;
    private boolean mHidden;

    ShellPhoneStatusBarPolicy(final Backend backend, final ErrorListener errorListener) {
        mBackend = backend;
        mErrorListener = errorListener;
    }

    static ShellPhoneStatusBarPolicy create(final ErrorListener errorListener) {
        final IBinder token = new Binder();
        final String owner = BuildConfig.APPLICATION_ID;
        return new ShellPhoneStatusBarPolicy(new Backend() {
            @Override
            public void hideTrayContent() throws ReflectiveOperationException {
                FrameworkRuntime.current().statusBar().hideTrayContent(token, owner);
                Log.i(TAG, "phone status bar content hidden for the Desktop tray");
            }

            @Override
            public void restore() throws ReflectiveOperationException {
                FrameworkRuntime.current().statusBar().restore(token, owner);
                Log.i(TAG, "phone status bar content restored");
            }
        }, errorListener);
    }

    synchronized void configure(final int desktopDisplayId) {
        final boolean phoneDesktop = desktopDisplayId == Display.DEFAULT_DISPLAY;
        if (phoneDesktop != mPhoneDesktop) {
            // A new session starts with its tray shown.
            mTrayVisible = true;
        }
        mPhoneDesktop = phoneDesktop;
        apply(mPhoneDesktop && mTrayVisible);
    }

    synchronized void setTrayVisible(final boolean visible) {
        mTrayVisible = visible;
        apply(mPhoneDesktop && mTrayVisible);
    }

    synchronized boolean isHidden() {
        return mHidden;
    }

    @Override
    public synchronized void close() {
        mPhoneDesktop = false;
        apply(false);
    }

    private void apply(final boolean hidden) {
        if (mHidden == hidden) {
            return;
        }
        try {
            if (hidden) {
                mBackend.hideTrayContent();
            } else {
                mBackend.restore();
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            // The bar stays as SystemUI shows it; the next configuration retries.
            mErrorListener.onError((hidden ? "could not hide" : "could not restore")
                    + " phone status bar content: " + ShellAccess.usefulMessage(error));
            return;
        }
        mHidden = hidden;
    }
}
