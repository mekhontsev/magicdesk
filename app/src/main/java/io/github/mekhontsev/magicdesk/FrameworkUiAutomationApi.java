package io.github.mekhontsev.magicdesk;

import android.app.UiAutomation;
import android.content.Context;
import android.os.Build;
import android.os.Looper;
import android.view.InputEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Shell-only entry to Android's automation connection; public APIs own the UI work. */
final class FrameworkUiAutomationApi {
    private FrameworkUiAutomationApi() { }

    /** Null means unavailable evidence; Android's negative task id means a non-task window. */
    static Integer windowTaskId(AccessibilityWindowInfo window) {
        final Method method = WindowTaskApi.GET_TASK_ID;
        if (method == null) return null;
        try { return (Integer) method.invoke(window); }
        catch (ReflectiveOperationException | RuntimeException error) { return null; }
    }

    private static final class WindowTaskApi {
        static final Method GET_TASK_ID = find();

        private static Method find() {
            try { return AccessibilityWindowInfo.class.getMethod("getTaskId"); }
            catch (ReflectiveOperationException | RuntimeException error) { return null; }
        }
    }

    static UiAutomation connect(final Context context) {
        UiAutomation automation = null;
        try {
            final Class<?> connectionType = Class.forName("android.app.IUiAutomationConnection");
            final Object connection = Class.forName("android.app.UiAutomationConnection")
                    .getConstructor().newInstance();
            automation = context != null && Build.VERSION.SDK_INT >= 34
                    ? (UiAutomation) UiAutomation.class.getConstructor(Context.class, connectionType)
                            .newInstance(context, connection)
                    : (UiAutomation) UiAutomation.class.getConstructor(Looper.class, connectionType)
                            .newInstance(Looper.getMainLooper(), connection);
            EventDrivenWaits.noteFrameworkWait(EventDrivenWaits.Reason.UI_AUTOMATION_CONNECTION);
            int flags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES;
            if (Build.VERSION.SDK_INT >= 31) {
                UiAutomation.class.getMethod("connectWithTimeout", int.class, long.class)
                        .invoke(automation, flags, 5000L);
            } else {
                UiAutomation.class.getMethod("connect", int.class).invoke(automation, flags);
            }
            return automation;
        } catch (ReflectiveOperationException | RuntimeException error) {
            if (automation != null) {
                try { disconnect(automation); }
                catch (RuntimeException cleanup) { error.addSuppressed(cleanup); }
            }
            final Throwable cause = error instanceof InvocationTargetException
                    ? ((InvocationTargetException) error).getTargetException() : error;
            throw new IllegalStateException("Android UI automation unavailable; another automation client "
                    + "may already own the connection: " + cause.getMessage(), cause);
        }
    }

    static boolean clearCache(UiAutomation automation) {
        if (Build.VERSION.SDK_INT >= 34) return automation.clearCache();
        try {
            Class<?> client = Class.forName("android.view.accessibility.AccessibilityInteractionClient");
            if (Build.VERSION.SDK_INT < 33) {
                client.getMethod("clearCache").invoke(client.getMethod("getInstance").invoke(null));
            } else {
                // Android 13 moved the cache from the process to the connection.
                Object id = UiAutomation.class.getMethod("getConnectionId").invoke(automation);
                Object cache = client.getMethod("getCache", int.class).invoke(null, id);
                if (cache == null) return false;
                cache.getClass().getMethod("clear").invoke(cache);
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    static void disconnect(final UiAutomation automation) {
        try {
            UiAutomation.class.getMethod("destroy").invoke(automation);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot release Android UI automation", error);
        }
    }

    static void target(final InputEvent event, final int displayId) {
        try {
            InputEvent.class.getMethod("setDisplayId", int.class).invoke(event, displayId);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot target input display", error);
        }
    }

    static void inject(final UiAutomation automation, final InputEvent event, final int displayId) {
        target(event, displayId);
        try {
            // A gesture must not pause for each window animation. Completion is observed separately.
            EventDrivenWaits.noteFrameworkWait(EventDrivenWaits.Reason.UI_AUTOMATION_INPUT);
            final boolean accepted = Build.VERSION.SDK_INT < 31 ? automation.injectInputEvent(event, true)
                    : (Boolean) UiAutomation.class.getMethod("injectInputEvent",
                            InputEvent.class, boolean.class, boolean.class).invoke(automation, event, true, false);
            if (!accepted) throw new IllegalStateException("Android rejected input injection");
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Android input injection failed", error);
        }
    }
}
