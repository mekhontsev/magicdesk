package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Process;
import android.view.SurfaceControl;

import java.lang.reflect.Method;

/** Optional input-occlusion capability for explicitly owned shell surfaces. */
final class FrameworkSurfaceInputApi {
    static final String PERMISSION = "android.permission.ACCESS_SURFACE_FLINGER";
    private final Method mSetTrustedOverlay;

    FrameworkSurfaceInputApi() throws ReflectiveOperationException {
        mSetTrustedOverlay = SurfaceControl.Transaction.class.getMethod(
                "setTrustedOverlay", SurfaceControl.class, boolean.class);
    }

    /** Call after observing the expected region; callback follows InputDispatcher's acknowledgement. */
    static void reportInputWindows(Runnable reported) throws ReflectiveOperationException {
        try (var transaction = new SurfaceControl.Transaction()) {
            SurfaceControl.Transaction.class.getMethod("addWindowInfosReportedListener", Runnable.class)
                    .invoke(transaction, reported);
            transaction.apply();
        }
    }

    void trustOwnedOverlay(final Context context, final Object ownedSurface)
            throws ReflectiveOperationException {
        if (context.checkPermission(PERMISSION, Process.myPid(), Process.myUid())
                != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Shell surface input requires " + PERMISSION);
        }
        if (!(ownedSurface instanceof SurfaceControl surface) || !surface.isValid()) {
            throw new IllegalArgumentException("Owned shell surface is unavailable");
        }
        try (var transaction = new SurfaceControl.Transaction()) {
            mSetTrustedOverlay.invoke(transaction, surface, true);
            FrameworkSurfaceCommit.apply(transaction, "Shell surface input");
        }
    }
}
