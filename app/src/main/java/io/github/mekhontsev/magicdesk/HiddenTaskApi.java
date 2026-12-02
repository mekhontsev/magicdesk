package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.app.TaskStackListener;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.Display;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

@SuppressLint("BlockedPrivateApi")
final class HiddenTaskApi {
    private static final int MAX_TASKS = 100;

    private HiddenTaskApi() {
    }

    static void moveTaskToFront(Object service, int taskId, Bundle options)
            throws ReflectiveOperationException {
        service.getClass().getMethod("moveTaskToFront",
                Class.forName("android.app.IApplicationThread"), String.class,
                int.class, int.class, Bundle.class)
                .invoke(service, null, "com.android.shell", taskId, 0, options);
    }

    static Object getService() throws ReflectiveOperationException {
        final Class<?> activityTaskManager =
                Class.forName("android.app.ActivityTaskManager");
        final Method getService =
                activityTaskManager.getDeclaredMethod("getService");
        getService.setAccessible(true);
        return getService.invoke(null);
    }

    static List<?> getTasks(
            final Object service,
            final int displayId) throws ReflectiveOperationException {
        return getTasks(service, displayId, MAX_TASKS);
    }

    static List<?> getTasks(
            final Object service,
            final int displayId,
            final int maxTasks) throws ReflectiveOperationException {
        // Task identity uses Intent filter fields, never arbitrary app extras.
        // Retaining extras can exhaust the shared Binder buffer during reads.
        final Object result = service.getClass()
                .getMethod(
                        "getTasks",
                        Integer.TYPE,
                        Boolean.TYPE,
                        Boolean.TYPE,
                        Integer.TYPE)
                .invoke(
                        service,
                        Integer.valueOf(maxTasks),
                        Boolean.FALSE,
                        Boolean.FALSE,
                        Integer.valueOf(displayId));
        if (!(result instanceof List)) {
            throw new IllegalStateException("getTasks returned no task list");
        }
        return (List<?>) result;
    }

    static List<?> getAllTasks(final Object service)
            throws ReflectiveOperationException {
        return getTasks(service, Display.INVALID_DISPLAY);
    }

    static Object takeTaskSnapshot(final int taskId) throws ReflectiveOperationException {
        return takeTaskSnapshot(getService(), taskId);
    }

    static Object takeTaskSnapshot(final Object service, final int taskId)
            throws ReflectiveOperationException {
        // Fresh pixels only. Never read or update the Recent-task snapshot cache.
        try {
            final Method manager;
            try {
                manager = service.getClass().getMethod("getTaskSnapshotManager");
            } catch (NoSuchMethodException absent) {
                return service.getClass().getMethod("takeTaskSnapshot", Integer.TYPE, Boolean.TYPE)
                        .invoke(service, taskId, false);
            }
            final Object snapshots = manager.invoke(service);
            return snapshots.getClass().getMethod("takeTaskSnapshot", int.class,
                    boolean.class, boolean.class, boolean.class)
                    .invoke(snapshots, taskId, false, false, false);
        } catch (java.lang.reflect.InvocationTargetException error) {
            if (error.getCause() instanceof RuntimeException cause) throw cause;
            throw error;
        }
    }

    static List<?> getRootTaskInfos(
            final Object service,
            final int displayId) throws ReflectiveOperationException {
        final Object result;
        if (displayId == Display.INVALID_DISPLAY) {
            result = service.getClass()
                    .getMethod("getAllRootTaskInfos")
                    .invoke(service);
        } else {
            result = service.getClass()
                    .getMethod("getAllRootTaskInfosOnDisplay", Integer.TYPE)
                    .invoke(service, Integer.valueOf(displayId));
        }
        if (result == null) {
            if (displayId == Display.INVALID_DISPLAY) {
                throw new IllegalStateException("global root task inventory is unavailable");
            }
            return Collections.emptyList();
        }
        if (!(result instanceof List)) {
            throw new IllegalStateException(
                    "root task query returned no task list");
        }
        return (List<?>) result;
    }

    static List<?> getRecentTasks(final Object service)
            throws ReflectiveOperationException {
        return getRecentTasks(service, 0, 0);
    }

    static List<?> getCallerRecentTasksIncludingExcluded(Object service)
            throws ReflectiveOperationException {
        return getRecentTasks(service, android.app.ActivityManager.RECENT_WITH_EXCLUDED,
                FrameworkUserApi.userId(android.os.Process.myUserHandle()));
    }

    private static List<?> getRecentTasks(Object service, int flags, int userId)
            throws ReflectiveOperationException {
        final Object slice = service.getClass()
                .getMethod(
                        "getRecentTasks",
                        Integer.TYPE,
                        Integer.TYPE,
                        Integer.TYPE)
                .invoke(service, Integer.valueOf(MAX_TASKS),
                        Integer.valueOf(flags), Integer.valueOf(userId));
        if (slice == null) {
            throw new IllegalStateException("getRecentTasks returned no result");
        }
        final Object result = slice.getClass().getMethod("getList").invoke(slice);
        if (!(result instanceof List)) {
            throw new IllegalStateException("getRecentTasks returned no task list");
        }
        return (List<?>) result;
    }

    static int startActivityFromRecents(
            final Object service,
            final int taskId) throws ReflectiveOperationException {
        return startActivityFromRecents(service, taskId, null);
    }

    static int startActivityFromRecents(Object service, int taskId, Bundle options)
            throws ReflectiveOperationException {
        final Object result = service.getClass()
                .getMethod("startActivityFromRecents", Integer.TYPE, Bundle.class)
                .invoke(service, Integer.valueOf(taskId), options);
        if (!(result instanceof Integer)) {
            throw new IllegalStateException(
                    "startActivityFromRecents returned no integer result");
        }
        return ((Integer) result).intValue();
    }

    static Object findTask(
            final Object service,
            final int displayId,
            final int taskId) throws ReflectiveOperationException {
        for (final Object task : getTasks(service, displayId)) {
            if (getTaskId(task) == taskId) {
                return task;
            }
        }
        return null;
    }

    static Object requireTask(
            final Object service,
            final int displayId,
            final int taskId) throws ReflectiveOperationException {
        final Object task = findTask(service, displayId, taskId);
        if (task == null) {
            throw new IllegalStateException(
                    "task " + taskId
                            + " not found on display " + displayId);
        }
        return task;
    }

    static Object requireTaskToken(
            final Object service,
            final int displayId,
            final int taskId) throws ReflectiveOperationException {
        return getTaskToken(requireTask(service, displayId, taskId));
    }

    static void resizeTaskBounds(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds) throws ReflectiveOperationException {
        if (bounds == null || bounds.isEmpty()) {
            throw new IllegalArgumentException("invalid bounds");
        }
        requireTask(service, displayId, taskId);
        // Match `am task resize`: ATM coordinates with native caption
        // transitions, unlike a competing synchronous bounds-only WCT.
        service.getClass().getMethod(
                "resizeTask", Integer.TYPE, Rect.class, Integer.TYPE)
                .invoke(service, Integer.valueOf(taskId), new Rect(bounds),
                        Integer.valueOf(0));
    }

    static Object requireRootTaskToken(final Object service, final int displayId,
            final int rootTaskId) throws ReflectiveOperationException {
        for (final Object root : getRootTaskInfos(service, displayId)) {
            if (getTaskId(root) == rootTaskId) {
                return getTaskToken(root);
            }
        }
        throw new IllegalStateException("root task " + rootTaskId
                + " not found on display " + displayId);
    }

    static int getTaskId(final Object task)
            throws ReflectiveOperationException {
        return getIntField(task, "taskId");
    }

    static int getTaskDisplayAreaFeatureId(final Object task)
            throws ReflectiveOperationException {
        return getIntField(task, "displayAreaFeatureId");
    }

    static int[] getRootTaskChildTaskIds(final Object rootTask)
            throws ReflectiveOperationException {
        final Object value = getField(rootTask, "childTaskIds");
        if (value == null) {
            return new int[0];
        }
        if (!(value instanceof int[])) {
            throw new IllegalStateException(
                    "root task child ids have an unexpected type");
        }
        return (int[]) value;
    }

    static int getTaskEffectiveUid(final Object task)
            throws ReflectiveOperationException {
        return getIntField(task, "effectiveUid");
    }

    static boolean isTaskVisible(final Object task)
            throws ReflectiveOperationException {
        return getBooleanField(task, "isVisible");
    }

    static boolean isTaskFocused(final Object task)
            throws ReflectiveOperationException {
        return getBooleanField(task, "isFocused");
    }

    static int getTaskWindowingMode(final Object task)
            throws ReflectiveOperationException {
        return getWindowConfigurationValue(task, "getWindowingMode");
    }

    static int getTaskActivityType(final Object task)
            throws ReflectiveOperationException {
        return getWindowConfigurationValue(task, "getActivityType");
    }

    static Rect readBounds(final Object task)
            throws ReflectiveOperationException {
        return readWindowConfigurationBounds(task, "getBounds");
    }

    static Rect readMaxBounds(final Object task)
            throws ReflectiveOperationException {
        return readWindowConfigurationBounds(task, "getMaxBounds");
    }

    private static Rect readWindowConfigurationBounds(
            final Object task,
            final String methodName) throws ReflectiveOperationException {
        final Object windowConfiguration = getWindowConfiguration(task);
        final Object bounds = windowConfiguration.getClass()
                .getMethod(methodName)
                .invoke(windowConfiguration);
        if (!(bounds instanceof Rect)) {
            throw new IllegalStateException(methodName + " returned no bounds");
        }
        return new Rect((Rect) bounds);
    }

    static Object getTaskToken(final Object task)
            throws ReflectiveOperationException {
        return getField(task, "token");
    }

    static boolean hasTaskLaunchCookie(final Object task, final android.os.IBinder cookie)
            throws ReflectiveOperationException {
        return getField(task, "launchCookies") instanceof List<?> cookies
                && cookies.contains(cookie);
    }

    static boolean isEmptyTask(final Object task) throws ReflectiveOperationException {
        return getIntField(task, "numActivities") == 0
                && getTaskBaseActivity(task) == null && getTaskTopActivity(task) == null;
    }

    static Object getContainerToken(final Object containerInfo)
            throws ReflectiveOperationException {
        return getField(containerInfo, "token");
    }

    static int getContainerFeatureId(final Object containerInfo)
            throws ReflectiveOperationException {
        return getIntField(containerInfo, "featureId");
    }

    static ComponentName getTaskTopActivity(final Object task)
            throws ReflectiveOperationException {
        return (ComponentName) getField(task, "topActivity");
    }

    static ComponentName getTaskBaseActivity(final Object task)
            throws ReflectiveOperationException {
        return (ComponentName) getField(task, "baseActivity");
    }

    static Intent getTaskBaseIntent(final Object task)
            throws ReflectiveOperationException {
        final Object value = getField(task, "baseIntent");
        return value instanceof Intent ? (Intent) value : null;
    }

    static boolean removeTask(final Object service, final int taskId)
            throws ReflectiveOperationException {
        for (final Method method : service.getClass().getMethods()) {
            final Class<?>[] parameterTypes = method.getParameterTypes();
            if ("removeTask".equals(method.getName())
                    && parameterTypes.length == 1
                    && parameterTypes[0] == Integer.TYPE) {
                final Object result = method.invoke(
                        service, Integer.valueOf(taskId));
                return !(result instanceof Boolean)
                        || ((Boolean) result).booleanValue();
            }
        }
        throw new NoSuchMethodException("removeTask(int)");
    }

    static Object getField(
            final Object target,
            final String name) throws ReflectiveOperationException {
        return target.getClass().getField(name).get(target);
    }

    static int getIntField(
            final Object target,
            final String name) throws ReflectiveOperationException {
        final Field field = target.getClass().getField(name);
        return field.getInt(target);
    }

    static boolean getBooleanField(
            final Object target,
            final String name) throws ReflectiveOperationException {
        final Field field = target.getClass().getField(name);
        return field.getBoolean(target);
    }

    static Object getWindowConfiguration(
            final Object task) throws ReflectiveOperationException {
        final Object configuration = getField(task, "configuration");
        return getField(configuration, "windowConfiguration");
    }

    private static int getWindowConfigurationValue(
            final Object task,
            final String methodName) throws ReflectiveOperationException {
        final Object windowConfiguration = getWindowConfiguration(task);
        return ((Integer) windowConfiguration.getClass()
                .getMethod(methodName)
                .invoke(windowConfiguration)).intValue();
    }

    static String getTaskPackage(final Object task) {
        final ComponentName component = getTaskComponent(task);
        return component == null ? null : component.getPackageName();
    }

    static ComponentName getTaskTopComponent(final Object task) {
        final Object topActivity = getOptionalField(task, "topActivity");
        return topActivity instanceof ComponentName
                ? (ComponentName) topActivity : getTaskComponent(task);
    }

    static ComponentName getTaskComponent(final Object task) {
        final String[] componentFields = {
                "baseActivity", "realActivity", "origActivity", "topActivity"
        };
        for (final String field : componentFields) {
            final Object value = getOptionalField(task, field);
            if (value instanceof ComponentName) {
                return (ComponentName) value;
            }
        }
        final Object baseIntent = getOptionalField(task, "baseIntent");
        if (baseIntent instanceof Intent) {
            final ComponentName component = ((Intent) baseIntent).getComponent();
            if (component != null) {
                return component;
            }
        }
        return null;
    }

    static int getTaskDisplayId(final Object task) {
        final Object value = getOptionalField(task, "displayId");
        return value instanceof Number ? ((Number) value).intValue() : -1;
    }

    static int getTaskUserId(final Object task) {
        final Object value = getOptionalField(task, "userId");
        return value instanceof Integer && ((Integer) value).intValue() >= 0
                ? ((Integer) value).intValue() : AppProfile.UNKNOWN_USER_ID;
    }

    static void registerTaskStackListener(
            final Object service,
            final TaskStackListener listener)
            throws ReflectiveOperationException {
        final Class<?> listenerClass =
                Class.forName("android.app.ITaskStackListener");
        service.getClass().getMethod(
                "registerTaskStackListener", listenerClass)
                .invoke(service, listener);
    }

    static void unregisterTaskStackListener(
            final Object service,
            final TaskStackListener listener)
            throws ReflectiveOperationException {
        final Class<?> listenerClass =
                Class.forName("android.app.ITaskStackListener");
        service.getClass().getMethod(
                "unregisterTaskStackListener", listenerClass)
                .invoke(service, listener);
    }

    private static Object getOptionalField(final Object target, final String name) {
        try {
            return getField(target, name);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }
}
