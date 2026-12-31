package io.github.mekhontsev.magicdesk;

import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.IBinder;

/** Activity launch primitives; no organizer ownership, HOME, or desktop policy. */
final class FrameworkActivityLaunchApi {
    private FrameworkActivityLaunchApi() { }

    static void setWindowingMode(ActivityOptions options, int mode) throws ReflectiveOperationException {
        ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class).invoke(options, mode);
    }

    static void setActivityType(ActivityOptions options, int type) throws ReflectiveOperationException {
        ActivityOptions.class.getMethod("setLaunchActivityType", int.class).invoke(options, type);
    }

    static void setTaskDisplayArea(ActivityOptions options, Object areaToken)
            throws ReflectiveOperationException {
        ActivityOptions.class.getMethod("setLaunchTaskDisplayArea",
                FrameworkRuntime.current().windowing().tokenClass()).invoke(options, areaToken);
    }

    static void setTaskDisplayAreaFeature(ActivityOptions options, int featureId)
            throws ReflectiveOperationException {
        ActivityOptions.class.getMethod("setLaunchTaskDisplayAreaFeatureId", int.class)
                .invoke(options, featureId);
    }

    static IBinder markLaunch(ActivityOptions options) throws ReflectiveOperationException {
        IBinder cookie = new android.os.Binder();
        ActivityOptions.class.getMethod("setLaunchCookie", IBinder.class).invoke(options, cookie);
        return cookie;
    }

    static void setTask(ActivityOptions options, int taskId) throws ReflectiveOperationException {
        ActivityOptions.class.getMethod("setLaunchTaskId", int.class).invoke(options, taskId);
    }

    static void avoidMoveToFront(ActivityOptions options) throws ReflectiveOperationException {
        ActivityOptions.class.getMethod("setAvoidMoveToFront").invoke(options);
    }

    private static final class Fullscreen {
        private static final java.lang.reflect.Method FORCE = findForceMode();

        private static java.lang.reflect.Method findForceMode() {
            try {
                return ActivityOptions.class.getMethod("setForceLaunchWindowingMode", int.class);
            } catch (NoSuchMethodException | SecurityException unavailable) {
                return null;
            }
        }

        static void request(ActivityOptions options) throws ReflectiveOperationException {
            setWindowingMode(options, 1);
            // Some launch policies interpret even empty bounds as a freeform request.
            // Prefer an explicit mode override; otherwise clear persisted freeform bounds.
            if (FORCE != null) FORCE.invoke(options, 1);
            else options.setLaunchBounds(new Rect());
        }
    }

    static ActivityOptions options(final int displayId, final boolean fullscreen, final Rect bounds)
            throws ReflectiveOperationException {
        if (displayId < 0) { throw new IllegalArgumentException("invalid display"); }
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(displayId);
        if (bounds != null) {
            if (fullscreen || bounds.isEmpty()) { throw new IllegalArgumentException("invalid freeform bounds"); }
            setWindowingMode(options, 5);
            setActivityType(options, FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD);
            options.setLaunchBounds(new Rect(bounds));
        } else if (fullscreen) {
            Fullscreen.request(options);
        }
        return options;
    }

    static void launch(final Object service, final Intent source, final int displayId,
            final boolean fullscreen, final Rect bounds) throws ReflectiveOperationException {
        if (source == null || source.getComponent() == null) {
            throw new IllegalArgumentException("an explicit Activity is required");
        }
        final Intent intent = new Intent(source).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        final ActivityOptions options = options(displayId, fullscreen, bounds);
        final int result = startActivity(service, intent, options);
        // ActivityManager.START_PERMISSION_DENIED is not in the public SDK.
        if (result == -94) throw new SecurityException("Android denied Activity launch on display " + displayId);
        if (result < 0) { throw new IllegalStateException("startActivity returned " + result); }
    }

    static int startActivity(Object service, Intent intent, ActivityOptions options)
            throws ReflectiveOperationException {
        return (Integer) service.getClass().getMethod("startActivity",
                Class.forName("android.app.IApplicationThread"), String.class, String.class,
                Intent.class, String.class, IBinder.class, String.class, Integer.TYPE,
                Integer.TYPE, Class.forName("android.app.ProfilerInfo"), Bundle.class)
                .invoke(service, null, "com.android.shell", null, intent, null, null,
                        null, -1, 0, null, options.toBundle());
    }

    static void send(final Context context, final PendingIntent intent, final int displayId, final Rect bounds)
            throws ReflectiveOperationException, PendingIntent.CanceledException {
        if (intent == null || !isActivity(intent)) {
            throw new IllegalArgumentException("an Activity PendingIntent is required");
        }
        final ActivityOptions options = options(displayId, bounds == null, bounds);
        AndroidPendingIntentOptions.allowSenderStart(options, false);
        intent.send(context, 0, null, null, null, null, options.toBundle());
    }

    static boolean isActivity(PendingIntent intent) {
        if (android.os.Build.VERSION.SDK_INT >= 31) return intent.isActivity();
        try {
            // Present but not part of the Android 11 public SDK.
            return (Boolean) PendingIntent.class.getMethod("isActivity").invoke(intent);
        } catch (ReflectiveOperationException unavailable) {
            throw new IllegalStateException("Cannot verify PendingIntent target type", unavailable);
        }
    }

    static void moveTask(final Object service, final int taskId, final int sourceDisplayId,
            final int targetDisplayId, final int userId, final Rect bounds) throws ReflectiveOperationException {
        final Object task = HiddenTaskApi.requireTask(service, sourceDisplayId, taskId);
        if (HiddenTaskApi.getTaskUserId(task) != userId) {
            throw new IllegalArgumentException("task profile changed");
        }
        if (HiddenTaskApi.getTaskActivityType(task) != FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD) {
            throw new IllegalArgumentException("only application tasks can be transferred");
        }
        final boolean transfer = sourceDisplayId != targetDisplayId;
        if (transfer && android.os.Build.VERSION.SDK_INT < 34) {
            // Before the shell transition queue, move the selected leaf, never its entire stack.
            startExisting(service, taskId, options(targetDisplayId, bounds == null, bounds));
            return;
        }
        final boolean reposition = transfer || HiddenTaskApi.getTaskWindowingMode(task) != (bounds == null ? 1 : 5);
        final FrameworkWindowGeometry.Plan currentGeometry = !reposition && bounds != null
                ? FrameworkWindowGeometry.capture(task) : null;
        if (reposition || currentGeometry != null && !bounds.equals(currentGeometry.displayBounds())) {
            // Launch options alone do not change an existing task's mode on all
            // firmware. Reuse the atomic transfer, without claiming Desktop.
            if (bounds == null) {
                TaskDisplayAreaLaunchCommand.moveExistingTaskAsFullscreen(service, taskId,
                        sourceDisplayId, targetDisplayId, DesktopTaskDensity.UNCHANGED);
            } else {
                TaskDisplayAreaLaunchCommand.moveExistingTaskAsFreeform(service, taskId,
                        sourceDisplayId, targetDisplayId, bounds, DesktopTaskDensity.UNCHANGED);
            }
            return;
        }
        // Steady-state activation changes only ordering, never mode or geometry.
        final ActivityOptions options = options(targetDisplayId, bounds == null,
                currentGeometry == null ? null : currentGeometry.logicalBounds);
        startExisting(service, taskId, options);
    }

    static void startExisting(Object service, int taskId, ActivityOptions options) throws ReflectiveOperationException {
        final int result = HiddenTaskApi.startActivityFromRecents(service, taskId, options.toBundle());
        if (result < 0) { throw new IllegalStateException("startActivityFromRecents returned " + result); }
    }
}
