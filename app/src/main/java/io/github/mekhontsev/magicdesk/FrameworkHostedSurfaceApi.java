package io.github.mekhontsev.magicdesk;

import android.view.SurfaceControl;
import java.lang.reflect.Method;

/** Optional ordering for borrowed app-owned surfaces; never reparents an Android task. */
final class FrameworkHostedSurfaceApi {
    private final Method relativeLayer;

    FrameworkHostedSurfaceApi() throws ReflectiveOperationException {
        relativeLayer = SurfaceControl.Transaction.class.getMethod("setRelativeLayer",
                SurfaceControl.class, SurfaceControl.class, int.class);
    }

    void order(SurfaceControl surface, SurfaceControl relative) throws ReflectiveOperationException {
        if (surface == null || relative == null || !surface.isValid() || !relative.isValid())
            throw new IllegalArgumentException("Hosted surface or parent anchor is unavailable");
        try (var transaction = new SurfaceControl.Transaction()) {
            relativeLayer.invoke(transaction, surface, relative, 1);
            FrameworkSurfaceCommit.apply(transaction, "Hosted surface ordering");
        }
    }
}
