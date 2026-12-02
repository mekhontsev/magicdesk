package io.github.mekhontsev.magicdesk;

import android.os.IBinder;

import java.lang.reflect.Method;

/** Shell-authorized SystemUI status bar disable records. */
final class FrameworkStatusBarApi {
    private Object mStatusBar;
    private Method mDisable;
    private int mTrayContentFlags;

    private synchronized void resolve() throws ReflectiveOperationException {
        if (mDisable != null) return;
        final IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "statusbar");
        if (binder == null) {
            throw new IllegalStateException("Android status bar service is unavailable");
        }
        mStatusBar = Class.forName("com.android.internal.statusbar.IStatusBarService$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, binder);
        final Class<?> manager = Class.forName("android.app.StatusBarManager");
        mTrayContentFlags = manager.getField("DISABLE_CLOCK").getInt(null)
                | manager.getField("DISABLE_SYSTEM_INFO").getInt(null)
                | manager.getField("DISABLE_NOTIFICATION_ICONS").getInt(null);
        mDisable = Class.forName("com.android.internal.statusbar.IStatusBarService")
                .getMethod("disable", int.class, IBinder.class, String.class);
    }

    /**
     * Hides the clock, system icons and notification icons the Desktop tray already shows.
     * Shade expansion, privacy indicators and navigation are left to SystemUI.
     */
    void hideTrayContent(final IBinder token, final String packageName)
            throws ReflectiveOperationException {
        resolve();
        disable(mTrayContentFlags, token, packageName);
    }

    /** Clears this token's record; SystemUI also clears it when the token's process dies. */
    void restore(final IBinder token, final String packageName)
            throws ReflectiveOperationException {
        resolve();
        disable(0, token, packageName);
    }

    private void disable(final int flags, final IBinder token, final String packageName)
            throws ReflectiveOperationException {
        if (token == null) throw new IllegalArgumentException("disable token is required");
        mDisable.invoke(mStatusBar, flags, token, packageName);
    }
}
