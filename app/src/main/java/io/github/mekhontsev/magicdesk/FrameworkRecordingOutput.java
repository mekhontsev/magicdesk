package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.graphics.Rect;
import android.os.Build;
import android.os.IBinder;
import android.os.RemoteException;
import android.view.Display;
import android.view.Surface;
import android.view.SurfaceControl;

/** A non-secure compositor output. Never use AUTO_MIRROR: losing a source must not select the phone. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class FrameworkRecordingOutput {
    private static final String NAME = "MagicDesk recording";

    static Runnable attach(IRecordingOutput owner, Display source, Rect size, Surface surface, int width, int height)
            throws ReflectiveOperationException, RemoteException {
        if (Build.VERSION.SDK_INT < 34) return legacy(source, size, surface, width, height);
        var scene = FrameworkRuntime.current().displayMirror().create(source.getDisplayId());
        var parent = owner.attach(surface, width, height, size.width(), size.height());
        if (parent == null) throw new IllegalStateException("Recording surface unavailable");
        try {
            scene.attach(surface, parent);
            return scene::close;
        } finally { parent.release(); }
    }

    private static int layerStack(Display display) throws ReflectiveOperationException {
        return (int) Display.class.getMethod("getLayerStack").invoke(display);
    }

    private static Runnable legacy(Display source, Rect size, Surface surface, int width, int height)
            throws ReflectiveOperationException {
        var destroy = SurfaceControl.class.getMethod("destroyDisplay", IBinder.class);
        var token = (IBinder) SurfaceControl.class.getMethod("createDisplay", String.class, boolean.class)
                .invoke(null, NAME, false);
        if (token == null) throw new IllegalStateException("No recording output");
        Runnable release = () -> {
            try { destroy.invoke(null, token); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        };
        try (var tx = new SurfaceControl.Transaction()) {
            var api = SurfaceControl.Transaction.class;
            api.getMethod("setDisplaySurface", IBinder.class, Surface.class).invoke(tx, token, surface);
            api.getMethod("setDisplayProjection", IBinder.class, int.class, Rect.class, Rect.class)
                    .invoke(tx, token, 0, size, new Rect(0, 0, width, height));
            api.getMethod("setDisplayLayerStack", IBinder.class, int.class).invoke(tx, token, layerStack(source));
            tx.apply();
            return release;
        } catch (ReflectiveOperationException | RuntimeException error) {
            ResourceCleanup.rollback(error, release);
            throw error;
        }
    }

    private FrameworkRecordingOutput() { }
}
