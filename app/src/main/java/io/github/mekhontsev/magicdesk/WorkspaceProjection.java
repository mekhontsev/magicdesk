package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;

import java.util.function.Consumer;

/** A window borrows a display output while visible. Its task is independent of surface recreation. */
final class WorkspaceProjection implements AutoCloseable {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Handler worker;
    private final DesktopDisplayInfo output;
    private final ApplicationWindow window;
    private final DisplayViewerConnection viewer;
    private final Consumer<Throwable> end;
    private final Matrix transform = new Matrix();
    final View view;
    private Surface surface;
    private ApplicationDisplay source;
    ApplicationDisplay source() { return source; }
    int sourceId() { return source == null ? -1 : source.id(); }
    private boolean attached, closed;
    private int width, height, density;

    WorkspaceProjection(Context context, Handler worker, DesktopDisplayInfo output, AndroidWindowTarget grant,
            java.util.function.IntConsumer ready, Consumer<Throwable> end) {
        this.worker = worker;
        this.output = output;
        this.end = end;
        viewer = new DisplayViewerConnection(worker::post, this::finish);
        window = new ApplicationWindow(worker, grant, error -> main.post(() -> finish(error)),
                () -> {}, mode -> {}) {
            @Override void syncViewer() {
                var current = suspended ? null : display;
                int task = observedTask;
                main.post(() -> {
                    if (WorkspaceProjection.this.closed) return;
                    source = current;
                    reconcile();
                    if (current != null) ready.accept(task);
                });
            }
            @Override void beforeResize() { }
            @Override void resized(boolean pixelsChanged) { }
            @Override void releaseOutput() { }
        };
        // SurfaceView supports explicit sibling composition order from API 36. Older releases
        // need TextureView for overlapping movable windows, not a readback through ImageReader.
        view = Build.VERSION.SDK_INT >= 36 ? direct(context) : texture(context);
        view.setFocusable(false);
        view.setOnGenericMotionListener((v, event) -> motion(event));
        view.setOnHoverListener((v, event) -> motion(event));
    }

    private View direct(Context context) {
        var panel = new SurfaceView(context);
        panel.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                surface = holder.getSurface();
                reconcile();
            }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) { }
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                surface = null;
                reconcile();
            }
        });
        return panel;
    }

    private View texture(Context context) {
        var panel = new TextureView(context);
        panel.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture buffer, int w, int h) {
                if (width > 0) buffer.setDefaultBufferSize(width, height);
                surface = new Surface(buffer);
                reconcile();
            }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture buffer) {
                surface.release();
                surface = null;
                reconcile();
                return true;
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture buffer, int w, int h) {
                if (width > 0) buffer.setDefaultBufferSize(width, height);
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture buffer) { }
        });
        return panel;
    }

    void order(int layer) {
        if (Build.VERSION.SDK_INT >= 36 && view instanceof SurfaceView panel) panel.setCompositionOrder(layer);
    }

    void configure(int w, int h, int dpi) {
        if (closed || w <= 0 || h <= 0) return;
        w = Math.max(320, w);
        h = Math.max(320, h);
        dpi = Math.max(80, Math.min(640, Math.min(dpi, Math.min(w, h) / 2)));
        if (width == w && height == h && density == dpi) return;
        width = w;
        height = h;
        density = dpi;
        if (view instanceof SurfaceView panel) panel.getHolder().setFixedSize(w, h);
        else if (view instanceof TextureView panel && panel.isAvailable())
            panel.getSurfaceTexture().setDefaultBufferSize(w, h);
        var spec = new VirtualDisplaySpec(w, h, dpi);
        worker.post(() -> {
            try { window.configure(spec); }
            catch (Exception | LinkageError error) { main.post(() -> finish(error)); }
        });
    }

    private void reconcile() {
        boolean visible = !closed && source != null && surface != null && surface.isValid() && view.isShown();
        if (visible == attached) return;
        attached = visible;
        if (!visible) { viewer.close(); return; }
        var display = source;
        try {
            viewer.attach(() -> display.viewer(output), surface, null, error -> {
                if (error != null) finish(error);
            });
        } catch (RuntimeException error) { finish(error); }
    }

    void visible(boolean shown) {
        view.setVisibility(shown ? View.VISIBLE : View.INVISIBLE);
        reconcile();
    }

    boolean motion(MotionEvent event) {
        if (!attached || view.getWidth() == 0 || view.getHeight() == 0) return true;
        transform.setScale((float) width / view.getWidth(), (float) height / view.getHeight());
        viewer.motion(event, transform);
        return true;
    }

    void key(KeyEvent event) { if (attached) viewer.key(event); }
    void releaseInput() { if (attached) viewer.releaseInput(); }
    private void finish(Throwable failure) { if (!closed) end.accept(failure); }

    @Override public void close() {
        if (closed) return;
        closed = true;
        reconcile();
        worker.post(window::close);
    }
}
