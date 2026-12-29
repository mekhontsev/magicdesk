package io.github.mekhontsev.magicdesk;

import android.graphics.Matrix;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceControl;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Ordered Binder work; UI callbacks never wait for a source application. */
final class DisplayViewerConnection {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r ->
            new Thread(r, "MagicDeskViewers"));
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    interface Opener { IDisplayViewer open() throws Exception; }
    private final java.util.concurrent.Executor mWorker;
    private IDisplayViewer mLease;
    private android.os.IBinder.DeathRecipient mDeathRecipient;
    private final java.util.function.Consumer<Throwable> mFailure;
    private volatile long mGeneration;
    /** The binding whose first refused event was reported; worker thread. */
    private long mRefusalReported;

    DisplayViewerConnection(java.util.function.Consumer<Throwable> failure) {
        this(WORKER, failure);
    }

    DisplayViewerConnection(java.util.concurrent.Executor worker, java.util.function.Consumer<Throwable> failure) {
        mWorker = worker;
        mFailure = failure;
    }

    void attach(DesktopDisplayInfo source, DesktopDisplayInfo output, DisplayPresentationMode mode,
            Surface surface, SurfaceControl parent,
            BuiltInWindowLauncher.Callback completion) {
        attach(() -> ShellAccess.openDisplayViewer(source, output, mode, new Binder()), surface, parent, completion);
    }

    void attach(Opener opener, Surface surface, SurfaceControl parent, BuiltInWindowLauncher.Callback completion) {
        final long generation = ++mGeneration;
        // Retain our own native reference across SurfaceView destruction and queueing.
        final android.os.Parcel parcel = android.os.Parcel.obtain();
        final Surface copy;
        final SurfaceControl parentCopy;
        try {
            surface.writeToParcel(parcel, 0);
            if (parent != null) parent.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            copy = Surface.CREATOR.createFromParcel(parcel);
            try { parentCopy = parent == null ? null : SurfaceControl.CREATOR.createFromParcel(parcel); }
            catch (RuntimeException error) { copy.release(); throw error; }
        } finally { parcel.recycle(); }
        mWorker.execute(() -> {
            try {
                release();
                if (generation != mGeneration) return;
                mLease = opener.open();
                final android.os.IBinder.DeathRecipient death = () -> mWorker.execute(() -> failed(generation,
                        new android.os.DeadObjectException()));
                mLease.asBinder().linkToDeath(death, 0);
                mDeathRecipient = death;
                mLease.attach(copy, parentCopy);
                complete(generation, completion, null);
            } catch (Exception error) {
                try { release(); } catch (Exception suppressed) { error.addSuppressed(suppressed); }
                complete(generation, completion, error);
            } finally { copy.release(); if (parentCopy != null) parentCopy.release(); }
        });
    }

    void motion(MotionEvent event, Matrix transform) {
        final long generation = mGeneration;
        final MotionEvent copy = MotionEvent.obtain(event);
        try {
            copy.transform(transform);
            mWorker.execute(() -> {
                try { if (generation == mGeneration && mLease != null) delivered(generation, mLease.motion(copy)); }
                catch (Exception error) { failed(generation, error); }
                finally { copy.recycle(); }
            });
        } catch (RuntimeException error) {
            copy.recycle();
            throw error;
        }
    }

    void key(KeyEvent event) {
        final long generation = mGeneration;
        final KeyEvent copy = new KeyEvent(event);
        mWorker.execute(() -> {
            try { if (generation == mGeneration && mLease != null) delivered(generation, mLease.key(copy)); }
            catch (Exception error) { failed(generation, error); }
        });
    }

    /**
     * Worker thread. The input system may refuse one event, such as part of a gesture whose
     * target changed; that drops the event, not the presentation. Only a failed lease ends it.
     */
    private void delivered(long generation, boolean accepted) {
        if (accepted || generation != mGeneration || mRefusalReported == generation) return;
        mRefusalReported = generation;
        CompatibilityDiagnostics.record("DISPLAY-VIEWER-002", "Display viewer input was refused",
                "The input system refused a forwarded event; later events continue");
    }

    void releaseInput() {
        final long generation = mGeneration;
        mWorker.execute(() -> {
            try { if (generation == mGeneration && mLease != null) mLease.releaseInput(); }
            catch (Exception error) { failed(generation, error); }
        });
    }

    void close() {
        close(error -> { });
    }

    void close(BuiltInWindowLauncher.Callback callback) {
        ++mGeneration;
        mWorker.execute(() -> {
            Throwable failure = null;
            try { release(); } catch (Exception error) { report(error); failure = error; }
            final Throwable result = failure;
            MAIN.post(() -> callback.onComplete(result));
        });
    }

    private void release() throws android.os.RemoteException {
        if (mLease != null) {
            final IDisplayViewer lease = mLease;
            mLease = null;
            final var death = mDeathRecipient;
            mDeathRecipient = null;
            try {
                if (death != null) lease.asBinder().unlinkToDeath(death, 0);
            } finally { lease.close(); }
        }
    }

    private void complete(long generation, BuiltInWindowLauncher.Callback callback, Throwable error) {
        MAIN.post(() -> { if (generation == mGeneration) callback.onComplete(error); });
    }

    private void failed(long generation, Exception error) {
        if (generation != mGeneration) return;
        try { release(); } catch (Exception suppressed) { error.addSuppressed(suppressed); }
        report(error);
        MAIN.post(() -> {
            if (generation != mGeneration) return;
            ++mGeneration;
            mFailure.accept(error);
        });
    }

    private static void report(Exception error) {
        CompatibilityDiagnostics.record("DISPLAY-VIEWER-001", "Display viewer operation failed",
                error.getMessage(), error);
    }
}
