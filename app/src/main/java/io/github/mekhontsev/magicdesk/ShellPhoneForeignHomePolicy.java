package io.github.mekhontsev.magicdesk;

import android.content.Intent;
import android.os.RemoteException;
import android.util.Log;
import android.view.Display;

import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Keeps another HOME out of the phone while a phone Desktop is configured.
 *
 * <p>Some firmware starts its own launcher for the Home key and gesture by component,
 * without consulting the preferred HOME or the role holder. Android then places that HOME
 * task in the focused task display area, which can be MagicDesk's chrome area above every
 * application. The start is cancelled and the existing phone Desktop is presented instead.
 */
final class ShellPhoneForeignHomePolicy implements ShellActivityStartController.Listener, AutoCloseable {
    interface Presenter {
        void presentPhoneDesktop() throws RemoteException;
    }

    interface ErrorListener {
        void onError(String message);
    }

    private static final String TAG = "MagicDeskTasks";
    private final String mOwnPackage;
    private final Presenter mPresenter;
    private final ErrorListener mErrorListener;
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "MagicDeskPhoneHome");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean mEnabled;
    private boolean mPresentationScheduled;

    ShellPhoneForeignHomePolicy(final String ownPackage, final Presenter presenter, final ErrorListener errorListener) {
        mOwnPackage = ownPackage;
        mPresenter = presenter;
        mErrorListener = errorListener;
    }

    void configure(final int desktopDisplayId) {
        mEnabled = desktopDisplayId == Display.DEFAULT_DISPLAY;
    }

    @Override
    public boolean onActivityStarting(final Intent intent, final String packageName) {
        if (intent == null || !shouldBlock(mEnabled, intent.getAction(), intent.getCategories(),
                packageName, mOwnPackage)) {
            return true;
        }
        synchronized (this) {
            if (mPresentationScheduled) return false;
            mPresentationScheduled = true;
        }
        try {
            mExecutor.execute(this::presentDesktop);
        } catch (RejectedExecutionException error) {
            synchronized (this) { mPresentationScheduled = false; }
            // Without a way to present Desktop, keep the system's HOME rather than none.
            return true;
        }
        Log.i(TAG, "replaced phone HOME start of " + packageName + " with the phone Desktop");
        return false;
    }

    private void presentDesktop() {
        try {
            if (mEnabled) mPresenter.presentPhoneDesktop();
        } catch (RemoteException | RuntimeException error) {
            mErrorListener.onError("could not present the phone Desktop for HOME: " + error);
        } finally {
            synchronized (this) { mPresentationScheduled = false; }
        }
    }

    static boolean shouldBlock(final boolean enabled, final String action, final Set<String> categories,
            final String packageName, final String ownPackage) {
        return enabled
                && Intent.ACTION_MAIN.equals(action)
                && categories != null
                && categories.contains(Intent.CATEGORY_HOME)
                && packageName != null
                && !packageName.equals(ownPackage);
    }

    @Override
    public void close() {
        mEnabled = false;
        mExecutor.shutdownNow();
    }
}
