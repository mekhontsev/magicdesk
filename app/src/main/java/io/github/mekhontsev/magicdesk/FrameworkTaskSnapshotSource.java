package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.graphics.Rect;
import android.view.Display;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Single typed reader for Android framework task state. */
final class FrameworkTaskSnapshotSource {
    private FrameworkTaskSnapshotSource() {
    }

    static Set<Integer> readApplicationUids(Object service, int displayId) throws ReflectiveOperationException {
        final Set<Integer> uids = new java.util.LinkedHashSet<>();
        for (Object task : HiddenTaskApi.getTasks(service, displayId)) {
            // Task owner and top activity can differ; neither observation requires the other.
            final int uid = readInt(task, "effectiveUid", -1);
            if (uid >= 10000) uids.add(uid);
            final Object info = readField(task, "topActivityInfo");
            if (info instanceof ActivityInfo activity && activity.applicationInfo != null
                    && activity.applicationInfo.uid >= 10000) uids.add(activity.applicationInfo.uid);
        }
        return Collections.unmodifiableSet(uids);
    }

    static Sample read(
            final Object service,
            final int displayId,
            final int limit,
            final FrameworkWindowingCompat compat)
            throws ReflectiveOperationException {
        return read(service, displayId, limit, compat, true);
    }

    static Sample read(
            final Object service,
            final int displayId,
            final int limit,
            final FrameworkWindowingCompat compat,
            final boolean includeClientState)
            throws ReflectiveOperationException {
        return read(
                service,
                displayId,
                limit,
                compat,
                includeClientState,
                false);
    }

    private static Sample read(
            final Object service,
            final int displayId,
            final int limit,
            final FrameworkWindowingCompat compat,
            final boolean includeClientState,
            final boolean includeTaskConfiguration)
            throws ReflectiveOperationException {
        if (service == null || limit <= 0 || compat == null) {
            throw new IllegalArgumentException("invalid task snapshot request");
        }
        final List<?> queriedTasks = HiddenTaskApi.getTasks(
                service, displayId, limit);
        return read(service, displayId, queriedTasks, compat, includeClientState, includeTaskConfiguration);
    }

    private static Sample read(Object service, int displayId, List<?> queriedTasks,
            FrameworkWindowingCompat compat, boolean includeClientState, boolean includeTaskConfiguration)
            throws ReflectiveOperationException {
        final OrderedTasks orderedTasks = orderByRootTaskHierarchy(
                queriedTasks,
                HiddenTaskApi.getRootTaskInfos(service, displayId));
        final List<FrameworkTaskSnapshot> snapshots = new ArrayList<>();
        for (final Object task : orderedTasks.tasks) {
            final int taskId = HiddenTaskApi.getTaskId(task);
            snapshots.add(readTask(
                    task, taskId,
                    orderedTasks.rootTaskIds.getOrDefault(
                            Integer.valueOf(taskId), Integer.valueOf(taskId))
                            .intValue(),
                    compat,
                    includeClientState,
                    includeTaskConfiguration));
        }
        return new Sample(orderedTasks.tasks, snapshots);
    }

    static FrameworkTaskSnapshot[] readArray(
            final Object service,
            final int displayId,
            final int limit,
            final FrameworkWindowingCompat compat)
            throws ReflectiveOperationException {
        final int targetDisplay = displayId < 0
                ? Display.INVALID_DISPLAY : displayId;
        final List<FrameworkTaskSnapshot> snapshots = read(
                service, targetDisplay, limit, compat, false).snapshots;
        return snapshots.toArray(new FrameworkTaskSnapshot[0]);
    }

    static FrameworkTaskInventory readInventory(Object service, int displayId, FrameworkWindowingCompat compat)
            throws ReflectiveOperationException {
        return new FrameworkTaskInventory(readArray(service, displayId, Integer.MAX_VALUE, compat));
    }

    static FrameworkTaskSnapshot[] readDiagnosticArray(
            final Object service,
            final int displayId,
            final int limit,
            final FrameworkWindowingCompat compat)
            throws ReflectiveOperationException {
        final int targetDisplay = displayId < 0
                ? Display.INVALID_DISPLAY : displayId;
        final List<FrameworkTaskSnapshot> snapshots = read(
                service,
                targetDisplay,
                limit,
                compat,
                false,
                true).snapshots;
        return snapshots.toArray(new FrameworkTaskSnapshot[0]);
    }

    static List<FrameworkTaskSnapshot> readWindowState(final Object service, final int displayId)
            throws ReflectiveOperationException {
        return readWindowState(service, displayId, Integer.MAX_VALUE);
    }

    static List<FrameworkTaskSnapshot> readWindowState(Object service, int displayId, List<?> queriedTasks)
            throws ReflectiveOperationException {
        return read(service, displayId, queriedTasks, FrameworkRuntime.current().windowingCompat(),
                false, false).snapshots;
    }

    static List<FrameworkTaskSnapshot> readWindowState(
            final Object service,
            final int displayId,
            final int limit) throws ReflectiveOperationException {
        return read(
                service,
                displayId,
                limit,
                FrameworkRuntime.current().windowingCompat(),
                false).snapshots;
    }

    record RootEntry(int taskId, int areaId, Object task) {
        Object token() throws ReflectiveOperationException { return HiddenTaskApi.getTaskToken(task); }
    }

    record HomeRoot(int rootId, int leafId, int area, int user, String component, Object token) {}

    /** Resolve a HOME root only when its entire contents are the indicated launcher. */
    static HomeRoot findHomeRoot(Object service, int display, int id) throws ReflectiveOperationException {
        for (Object root : HiddenTaskApi.getRootTaskInfos(service, display)) {
            final int rootId = HiddenTaskApi.getTaskId(root);
            final int[] children = HiddenTaskApi.getRootTaskChildTaskIds(root);
            if (children.length > 1) continue;
            final int leafId = children.length == 0 ? rootId : children[0];
            if (id != rootId && id != leafId) continue;
            if (HiddenTaskApi.getTaskActivityType(root) != FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME
                    || HiddenTaskApi.getTaskDisplayId(root) != display) return null;
            final int area = HiddenTaskApi.getTaskDisplayAreaFeatureId(root);
            final Object leaf = rootId == leafId ? root : HiddenTaskApi.findTask(service, display, leafId);
            if (leaf == null || area < 0 || HiddenTaskApi.getTaskDisplayAreaFeatureId(leaf) != area
                    || HiddenTaskApi.getTaskDisplayId(leaf) != display) return null;
            final String component = flatten(HiddenTaskApi.getTaskComponent(leaf));
            if (component.isEmpty() || !component.equals(flatten(HiddenTaskApi.getTaskTopComponent(leaf))))
                return null;
            return new HomeRoot(rootId, leafId, area, HiddenTaskApi.getTaskUserId(leaf),
                    component, HiddenTaskApi.getTaskToken(root));
        }
        return null;
    }

    /** Complete top-first root order, independent of leaf-task limits or application state. */
    static List<RootEntry> readRoots(final Object service, final int displayId)
            throws ReflectiveOperationException {
        final List<?> roots = HiddenTaskApi.getRootTaskInfos(service, displayId);
        final List<RootEntry> result = new ArrayList<>(roots.size());
        for (final Object root : roots) {
            result.add(new RootEntry(HiddenTaskApi.getTaskId(root),
                    readInt(root, "displayAreaFeatureId", -1), root));
        }
        return result;
    }

    static FrameworkTaskSnapshot findTask(
            final Object service,
            final int displayId,
            final int taskId) throws ReflectiveOperationException {
        final Object task = HiddenTaskApi.findTask(service, displayId, taskId);
        if (task == null) return null;
        // The last parent publishing a leaf wins, as in the complete hierarchy sample.
        int parent = taskId;
        for (final Object root : HiddenTaskApi.getRootTaskInfos(service, displayId)) {
            for (final int child : HiddenTaskApi.getRootTaskChildTaskIds(root)) {
                if (child == taskId) {
                    parent = HiddenTaskApi.getTaskId(root);
                    break;
                }
            }
        }
        return readTask(task, taskId, parent, FrameworkRuntime.current().windowingCompat(), false, false);
    }

    private static FrameworkTaskSnapshot readTask(
            final Object task,
            final int taskId,
            final int rootTaskId,
            final FrameworkWindowingCompat compat,
            final boolean includeClientState,
            final boolean includeTaskConfiguration)
            throws ReflectiveOperationException {
        // TaskInfo already contains the density. Read one configuration for mode,
        // bounds and presentation without enabling the optional device diagnostics.
        final Object configuration = HiddenTaskApi.getTaskConfiguration(task);
        final Object windowConfiguration = HiddenTaskApi.windowConfigurationOf(configuration);
        final int density = readInt(configuration, "densityDpi", -1);
        final int windowingMode = HiddenTaskApi.windowingModeOf(windowConfiguration);
        final int displayId = HiddenTaskApi.getTaskDisplayId(task);
        final boolean visible = readBoolean(task, "isVisible", false);
        final boolean focused = readBoolean(task, "isFocused", false);
        final Rect bounds = (Rect) windowConfiguration.getClass()
                .getMethod("getBounds")
                .invoke(windowConfiguration);
        final ComponentName component = HiddenTaskApi.getTaskComponent(task);
        final ComponentName topActivity =
                HiddenTaskApi.getTaskTopComponent(task);
        final Object topActivityInfo = readField(task, "topActivityInfo");
        final String topPackage = topActivityInfo instanceof ActivityInfo
                ? ((ActivityInfo) topActivityInfo).packageName
                : topActivity == null ? null : topActivity.getPackageName();
        final ActivityInfo activityInfo = topActivityInfo instanceof ActivityInfo
                ? (ActivityInfo) topActivityInfo : null;
        return new FrameworkTaskSnapshot(
                task,
                rootTaskId,
                taskId,
                displayId,
                readInt(task, "displayAreaFeatureId", -1),
                windowingMode,
                HiddenTaskApi.activityTypeOf(windowConfiguration),
                component,
                topActivity,
                flatten(component),
                flatten(topActivity),
                component == null ? null : component.getPackageName(),
                topPackage,
                activityInfo == null || activityInfo.applicationInfo == null
                        ? -1 : activityInfo.applicationInfo.uid,
                activityInfo == null ? null : activityInfo.processName,
                bounds,
                visible,
                focused,
                visible && includeClientState
                        ? compat.readRequestedVisibleTypes(task) : null,
                includeTaskConfiguration
                        ? readTaskConfiguration(task, configuration, density) : null,
                HiddenTaskApi.getTaskUserId(task),
                FrameworkWindowGeometry.scale(task, windowingMode), density);
    }

    private static FrameworkTaskSnapshot.TaskConfiguration
            readTaskConfiguration(final Object task, Object configuration, int density) {
        final var result = new FrameworkTaskSnapshot.TaskConfiguration(
                density, readInt(configuration, "screenWidthDp", -1),
                readInt(configuration, "screenHeightDp", -1),
                readInt(configuration, "smallestScreenWidthDp", -1));
        final var policy = PlatformDrivers.current().windowing().freeformMultiplicity();
        if (policy != null) result.freeformMultiplicity = policy.describe(task);
        return result;
    }

    static OrderedTasks orderByRootTaskHierarchy(
            final List<?> queriedTasks,
            final List<?> rootTasks) throws ReflectiveOperationException {
        final Map<Integer, Object> tasksById = new LinkedHashMap<>();
        if (queriedTasks != null) {
            for (final Object task : queriedTasks) {
                tasksById.put(
                        Integer.valueOf(HiddenTaskApi.getTaskId(task)), task);
            }
        }

        final List<Object> ordered = new ArrayList<>();
        final Map<Integer, Integer> rootTaskIds = new HashMap<>();
        final Set<Integer> emitted = new HashSet<>();
        if (rootTasks != null) {
            for (final Object rootTask : rootTasks) {
                final int rootTaskId = HiddenTaskApi.getTaskId(rootTask);
                final int[] childTaskIds =
                        HiddenTaskApi.getRootTaskChildTaskIds(rootTask);
                for (final int childTaskId : childTaskIds) {
                    final Integer childKey = Integer.valueOf(childTaskId);
                    rootTaskIds.put(childKey, Integer.valueOf(rootTaskId));
                    final Object task = tasksById.get(childKey);
                    if (task != null && emitted.add(childKey)) {
                        ordered.add(task);
                    }
                }
                final Integer rootKey = Integer.valueOf(rootTaskId);
                rootTaskIds.putIfAbsent(rootKey, rootKey);
                final Object rootEntry = tasksById.get(rootKey);
                if (rootEntry != null && emitted.add(rootKey)) {
                    ordered.add(rootEntry);
                }
            }
        }
        for (final Map.Entry<Integer, Object> entry : tasksById.entrySet()) {
            if (emitted.add(entry.getKey())) {
                rootTaskIds.putIfAbsent(entry.getKey(), entry.getKey());
                ordered.add(entry.getValue());
            }
        }
        return new OrderedTasks(ordered, rootTaskIds);
    }

    private static String flatten(final ComponentName component) {
        return component == null ? "" : component.flattenToShortString();
    }

    private static Object readField(final Object target, final String name) {
        try {
            final Field field = target.getClass().getField(name);
            return field.get(target);
        } catch (ReflectiveOperationException | RuntimeException error) {
            return null;
        }
    }

    private static boolean readBoolean(
            final Object target,
            final String name,
            final boolean fallback) {
        try {
            return HiddenTaskApi.getBooleanField(target, name);
        } catch (ReflectiveOperationException | RuntimeException error) {
            return fallback;
        }
    }

    private static int readInt(
            final Object target,
            final String name,
            final int fallback) {
        try {
            return HiddenTaskApi.getIntField(target, name);
        } catch (ReflectiveOperationException | RuntimeException error) {
            return fallback;
        }
    }

    static final class Sample {
        final List<?> rawTasks;
        final List<FrameworkTaskSnapshot> snapshots;

        Sample(
                final List<?> rawTasks,
                final List<FrameworkTaskSnapshot> snapshots) {
            this.rawTasks = rawTasks == null
                    ? Collections.emptyList() : rawTasks;
            this.snapshots = Collections.unmodifiableList(
                    new ArrayList<>(snapshots));
        }
    }

    static final class OrderedTasks {
        final List<?> tasks;
        final Map<Integer, Integer> rootTaskIds;

        OrderedTasks(
                final List<?> tasks,
                final Map<Integer, Integer> rootTaskIds) {
            this.tasks = Collections.unmodifiableList(
                    new ArrayList<>(tasks));
            this.rootTaskIds = Collections.unmodifiableMap(
                    new HashMap<>(rootTaskIds));
        }
    }
}
