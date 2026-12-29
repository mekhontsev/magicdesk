package io.github.mekhontsev.magicdesk;

import android.app.Presentation;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** App-owned window for a recorder. Shell owns the mirror and encoder, not Android UI. */
final class RecordingOutput extends IRecordingOutput.Stub implements SurfaceHolder.Callback, AutoCloseable {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CompletableFuture<SurfaceControl> ready = new CompletableFuture<>();
    private final int displayId;
    private DisplayConnections.Watch source;
    private VirtualDisplay sink;
    private Presentation window;
    private SurfaceView view;

    RecordingOutput(int displayId) { this.displayId = displayId; }

    void watch(Runnable removed) {
        main.post(() -> {
            source = DisplayConnections.watch(displayId, removed);
            if (!source.connected()) removed.run();
        });
    }

    @Override public SurfaceControl attach(Surface encoder, int width, int height, int sourceWidth, int sourceHeight) {
        if (!main.post(() -> {
            try {
                if (ready.isDone()) return;
                var context = MagicDeskApplication.applicationContext();
                // No AUTO_MIRROR: losing the source must never record the phone.
                sink = context.getSystemService(DisplayManager.class).createVirtualDisplay(
                        "MagicDesk recording", width, height, 160, encoder,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
                if (sink == null) throw new IllegalStateException("No recording output");
                window = new Presentation(context, sink.getDisplay());
                window.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
                window.getWindow().setDecorFitsSystemWindows(false);
                view = new SurfaceView(window.getContext());
                view.getHolder().setFixedSize(sourceWidth, sourceHeight);
                view.getHolder().addCallback(this);
                window.setContentView(view);
                window.show();
            } catch (RuntimeException error) { ready.completeExceptionally(error); }
            finally { encoder.release(); }
        })) {
            encoder.release();
            throw new IllegalStateException("Recording UI thread unavailable");
        }
        try {
            // EVENT_WAIT: the recording surface exists, or abort startup and release the output.
            return ready.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Recording attachment interrupted", error);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
            throw new IllegalStateException("Recording attachment failed: " + error.getMessage(), error);
        }
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        if (ready.isDone()) return;
        // Binder consumes its return value. Retain the SurfaceView's own control.
        var parcel = Parcel.obtain();
        try {
            view.getSurfaceControl().writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            ready.complete(SurfaceControl.CREATOR.createFromParcel(parcel));
        } catch (RuntimeException error) { ready.completeExceptionally(error); }
        finally { parcel.recycle(); }
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { }

    @Override public void close() {
        main.post(() -> {
            if (source != null) source.close();
            ready.cancel(false);
            ResourceCleanup.run(() -> { if (window != null) window.dismiss(); },
                    () -> { if (sink != null) sink.release(); });
        });
    }
}
