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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@SuppressLint("BlockedPrivateApi")
final class HiddenTaskApi {
    private HiddenTaskApi() {
    }

    // Keep only class metadata, never a service instance or an observed task list.
    private static volatile InventoryMethods sInventory;

    private record InventoryMethods(Class<?> type, Method tasks, Method roots, Method displayRoots) {
        static InventoryMethods resolve(Object service) {
            Class<?> type = service.getClass();
            InventoryMethods cached = sInventory;
            if (cached != null && cached.type == type) return cached;
            Method tasks = find(type, "getTasks", int.class, boolean.class, boolean.class, int.class);
            if (tasks == null) tasks = find(type, "getTasks", int.class, boolean.class, boolean.class);
            if (tasks == null) tasks = find(type, "getTasks", int.class);
            Method roots = find(type, "getAllRootTaskInfos");
            Method displayRoots = find(type, "getAllRootTaskInfosOnDisplay", int.class);
            return sInventory = new InventoryMethods(type, tasks,
                    roots != null ? roots : find(type, "getAllStackInfos"),
                    displayRoots != null ? displayRoots : find(type, "getAllStackInfosOnDisplay", int.class));
        }

        private static Method find(Class<?> type, String name, Class<?>... parameters) {
            try { return type.getMethod(name, parameters); }
            catch (NoSuchMethodException absent) { return null; }
        }
    }

    /** Android 11 exposes ordering through StackInfo, not a task with an organizer token. */
    private record StackHierarchy(int id, int[] children) {}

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
        // A partial live inventory cannot establish absence for cleanup or exact task lookup.
        // Observers and diagnostics supply their own explicit sampling limits.
        return getTasks(service, displayId, Integer.MAX_VALUE);
    }

    static List<?> getTasks(
            final Object service,
            final int displayId,
            final int maxTasks) throws ReflectiveOperationException {
        // Task identity uses Intent filter fields, never arbitrary app extras.
        // Retaining extras can exhaust the shared Binder buffer during reads.
        final Method tasks = InventoryMethods.resolve(service).tasks;
        if (tasks == null) throw new NoSuchMethodException("No running task inventory");
        final int arity = tasks.getParameterCount();
        final boolean filter = arity != 4 && displayId != Display.INVALID_DISPLAY;
        // A global sample may be entirely occupied by tasks on other displays.
        final int limit = filter ? Integer.MAX_VALUE : maxTasks;
        final Object result = switch (arity) {
            case 4 -> tasks.invoke(service, limit, false, false, displayId);
            case 3 -> tasks.invoke(service, limit, false, false);
            default -> tasks.invoke(service, limit);
        };
        if (!(result instanceof List<?> all)) {
            throw new IllegalStateException("getTasks returned no task list");
        }
        if (!filter) return all;
        final List<Object> selected = new ArrayList<>();
        for (Object task : all) {
            if (selected.size() >= maxTasks) break;
            if (getIntField(task, "displayId") == displayId) selected.add(task);
        }
        return selected;
    }

    static List<?> getAllTasks(final Object service)
            throws ReflectiveOperationException {
        return getTasks(service, Display.INVALID_DISPLAY);
    }

    /** One preparation phase. Do not retain across a submission or a wait. */
    static final class DisplayTasks {
        private final Object service;
        private final int displayId;
        private List<?> tasks;
        private final Map<Integer, Object> byId = new HashMap<>();
        private int indexed;

        DisplayTasks(Object service, int displayId) {
            this.service = service;
            this.displayId = displayId;
        }

        List<?> all() throws ReflectiveOperationException {
            if (tasks == null) tasks = getTasks(service, displayId);
            return tasks;
        }

        Object find(int id) throws ReflectiveOperationException {
            Object known = byId.get(id);
            if (known != null) return known;
            List<?> list = all();
            while (indexed < list.size()) {
                Object task = list.get(indexed);
                int taskId = getTaskId(task);
                indexed++;
                byId.putIfAbsent(taskId, task);
                if (taskId == id) return task;
            }
            return null;
        }

        Object require(int id) throws ReflectiveOperationException {
            Object task = find(id);
            if (task == null) throw missingTask(displayId, id);
            return task;
        }

        Object token(int id) throws ReflectiveOperationException {
            return getTaskToken(require(id));
        }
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
        final InventoryMethods api = InventoryMethods.resolve(service);
        final boolean all = displayId == Display.INVALID_DISPLAY;
        final Method roots = all ? api.roots : api.displayRoots;
        if (roots == null) throw new NoSuchMethodException("No task hierarchy for display " + displayId);
        final Object result = all ? roots.invoke(service) : roots.invoke(service, displayId);
        if (!(result instanceof List<?> entries)) {
            throw new IllegalStateException("root task inventory unavailable for display " + displayId);
        }
        if (!roots.getName().startsWith("getAllStackInfos")) return entries;
        final List<StackHierarchy> stacks = new ArrayList<>(entries.size());
        for (Object stack : entries) {
            stacks.add(new StackHierarchy(getIntField(stack, "stackId"), (int[]) getField(stack, "taskIds")));
        }
        return stacks;
    }

    static List<?> getRecentTasks(final Object service, final int userId)
            throws ReflectiveOperationException {
        return getRecentTasks(service, 0, userId);
    }

    static List<?> getRecentTasksIncludingExcluded(Object service, int userId)
            throws ReflectiveOperationException {
        return getRecentTasks(service, android.app.ActivityManager.RECENT_WITH_EXCLUDED, userId);
    }

    private static List<?> getRecentTasks(Object service, int flags, int userId)
            throws ReflectiveOperationException {
        if (userId < 0) throw new IllegalArgumentException("Recents requires an explicit user");
        final Object slice = service.getClass()
                .getMethod(
                        "getRecentTasks",
                        Integer.TYPE,
                        Integer.TYPE,
                        Integer.TYPE)
                .invoke(service, Integer.valueOf(Integer.MAX_VALUE),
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
            throw missingTask(displayId, taskId);
        }
        return task;
    }

    private static IllegalStateException missingTask(int displayId, int taskId) {
        return new IllegalStateException("task " + taskId + " not found on display " + displayId);
    }

    static Object requireTaskToken(
            final Object service,
            final int displayId,
            final int taskId) throws ReflectiveOperationException {
        return getTaskToken(requireTask(service, displayId, taskId));
    }

    static void resizeTaskBounds(
            final Object service,
            final Object task,
            final Rect bounds) throws ReflectiveOperationException {
        if (bounds == null || bounds.isEmpty()) {
            throw new IllegalArgumentException("invalid bounds");
        }
        // Match `am task resize`: ATM coordinates with native caption
        // transitions, unlike a competing synchronous bounds-only WCT.
        final Method resize = service.getClass().getMethod("resizeTask", int.class, Rect.class, int.class);
        final Class<?> resultType = resize.getReturnType();
        if (resultType != void.class && resultType != boolean.class) {
            throw new IllegalStateException("unrecognized resizeTask result: " + resultType.getName());
        }
        final int id = getTaskId(task);
        final Object result = resize.invoke(service, id, new Rect(bounds), 0);
        if (Boolean.FALSE.equals(result)) throw new IllegalStateException("resizeTask refused task " + id);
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
        if (task instanceof StackHierarchy stack) return stack.id;
        return getIntField(task, "taskId");
    }

    static int getTaskDisplayAreaFeatureId(final Object task)
            throws ReflectiveOperationException {
        return getIntField(task, "displayAreaFeatureId");
    }

    static int requireTaskDisplayAreaFeatureId(Object task) throws ReflectiveOperationException {
        final int feature = getTaskDisplayAreaFeatureId(task);
        if (feature < 0) throw new IllegalStateException("Unknown display area for task " + getTaskId(task));
        return feature;
    }

    static int[] getRootTaskChildTaskIds(final Object rootTask)
            throws ReflectiveOperationException {
        final Object value = rootTask instanceof StackHierarchy stack ? stack.children : getField(rootTask, "childTaskIds");
        if (value == null) {
            return new int[0];
        }
        if (!(value instanceof int[])) {
            throw new IllegalStateException(
                    "root task child ids have an unexpected type");
        }
        return (int[]) value;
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
        return windowingModeOf(getWindowConfiguration(task));
    }

    static int getTaskActivityType(final Object task)
            throws ReflectiveOperationException {
        return activityTypeOf(getWindowConfiguration(task));
    }

    static int windowingModeOf(Object windowConfiguration) throws ReflectiveOperationException {
        return getWindowConfigurationValue(windowConfiguration, "getWindowingMode");
    }

    static int activityTypeOf(Object windowConfiguration) throws ReflectiveOperationException {
        return getWindowConfigurationValue(windowConfiguration, "getActivityType");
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

    static Object findByLaunchCookie(List<?> tasks, android.os.IBinder cookie) throws ReflectiveOperationException {
        java.util.Objects.requireNonNull(cookie);
        for (Object task : tasks) if (hasTaskLaunchCookie(task, cookie)) return task;
        return null;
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
        final Method remove = service.getClass().getMethod("removeTask", int.class);
        if (remove.getReturnType() != boolean.class) {
            throw new IllegalStateException("unrecognized removeTask result: " + remove.getReturnType().getName());
        }
        return (boolean) remove.invoke(service, taskId);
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

    static Object getTaskConfiguration(Object task) throws ReflectiveOperationException {
        return getField(task, "configuration");
    }

    static Object windowConfigurationOf(Object configuration) throws ReflectiveOperationException {
        return getField(configuration, "windowConfiguration");
    }

    static Object getWindowConfiguration(Object task) throws ReflectiveOperationException {
        return windowConfigurationOf(getTaskConfiguration(task));
    }

    private static int getWindowConfigurationValue(
            final Object windowConfiguration,
            final String methodName) throws ReflectiveOperationException {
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
