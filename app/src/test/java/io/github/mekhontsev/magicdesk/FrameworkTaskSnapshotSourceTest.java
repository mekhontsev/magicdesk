package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;

public final class FrameworkTaskSnapshotSourceTest {
    @Test
    public void rootHierarchyRestoresCrossParentZOrderAndRootIds()
            throws Exception {
        final FakeTask fullscreenPeer = new FakeTask(20);
        final FakeTask focusedWindow = new FakeTask(10);
        final FakeTask desktopHost = new FakeTask(31);

        final FrameworkTaskSnapshotSource.OrderedTasks ordered =
                FrameworkTaskSnapshotSource.orderByRootTaskHierarchy(
                        Arrays.asList(
                                fullscreenPeer,
                                focusedWindow,
                                desktopHost),
                        Arrays.asList(
                                new FakeRootTask(10, 10),
                                new FakeRootTask(20, 20),
                                new FakeRootTask(30, 31)));

        assertEquals(
                Arrays.asList(focusedWindow, fullscreenPeer, desktopHost),
                ordered.tasks);
        assertEquals(Integer.valueOf(10),
                ordered.rootTaskIds.get(Integer.valueOf(10)));
        assertEquals(Integer.valueOf(20),
                ordered.rootTaskIds.get(Integer.valueOf(20)));
        assertEquals(Integer.valueOf(30),
                ordered.rootTaskIds.get(Integer.valueOf(31)));
    }

    @Test
    public void tasksMissingFromRootSnapshotRetainBinderOrder() throws Exception {
        final FakeTask rooted = new FakeTask(10);
        final FakeTask transientTask = new FakeTask(40);

        final FrameworkTaskSnapshotSource.OrderedTasks ordered =
                FrameworkTaskSnapshotSource.orderByRootTaskHierarchy(
                        Arrays.asList(transientTask, rooted),
                        Arrays.asList(new FakeRootTask(10, 10)));

        assertEquals(Arrays.asList(rooted, transientTask), ordered.tasks);
        assertEquals(Integer.valueOf(40),
                ordered.rootTaskIds.get(Integer.valueOf(40)));
    }

    public static final class RootInventory {
        int calls;
        public java.util.List<?> getAllRootTaskInfosOnDisplay(int display) {
            assertEquals(7, display);
            calls++;
            return java.util.List.of(new RootIdentity(51, 1), new RootIdentity(52, 100),
                    new FakeTask(53));
        }
    }

    public static final class RootIdentity {
        public final int taskId, displayAreaFeatureId;
        RootIdentity(int id, int area) { taskId = id; displayAreaFeatureId = area; }
    }

    @Test public void rootOrderDoesNotInspectApplicationsOrRequireWindowConfiguration() throws Exception {
        final RootInventory service = new RootInventory();
        final var roots = FrameworkTaskSnapshotSource.readRoots(service, 7);
        assertEquals(java.util.List.of(51, 52, 53), roots.stream()
                .map(FrameworkTaskSnapshotSource.RootEntry::taskId).toList());
        assertEquals(java.util.List.of(1, 100, -1), roots.stream()
                .map(FrameworkTaskSnapshotSource.RootEntry::areaId).toList());
        assertEquals(1, service.calls);
    }

    public static final class TargetTask {
        public int taskId = 103, displayId = 7;
        public final TargetConfiguration configuration = new TargetConfiguration();
    }

    public static final class TargetConfiguration {
        public final TargetWindow windowConfiguration = new TargetWindow();
        public int densityDpi = 212;
    }

    public static final class TargetWindow {
        public int getWindowingMode() { return 1; }
        public int getActivityType() { return 1; }
        public android.graphics.Rect getBounds() { return null; }
    }

    public static final class TargetService {
        int rootReads;
        public java.util.List<?> getTasks(int limit, boolean visibleOnly, boolean extras, int display) {
            assertEquals(7, display);
            return java.util.List.of(new FakeTask(101), new TargetTask());
        }
        public java.util.List<?> getAllRootTaskInfosOnDisplay(int display) {
            rootReads++;
            return java.util.List.of(new FakeRootTask(91, 101, 103), new FakeRootTask(92, 103));
        }
    }

    @Test public void exactSnapshotProjectsOnlyTheTargetAndKeepsHierarchySemantics() throws Exception {
        final var service = new TargetService();
        org.junit.Assert.assertNull(FrameworkTaskSnapshotSource.findTask(service, 7, 404));
        assertEquals(0, service.rootReads);
        final var target = FrameworkTaskSnapshotSource.findTask(service, 7, 103);
        assertEquals(103, target.taskId);
        assertEquals(212, target.densityDpi);
        org.junit.Assert.assertFalse(target.taskConfigurationKnown);
        assertEquals(92, target.rootTaskId);
        assertEquals(1, service.rootReads);
    }

    public static final class CrowdedDisplay {
        int taskReads;
        public java.util.List<?> getTasks(int limit, boolean visibleOnly, boolean extras, int display) {
            assertEquals(7, display);
            taskReads++;
            return java.util.stream.IntStream.range(0, Math.min(limit, 257)).mapToObj(id -> {
                TargetTask task = new TargetTask();
                task.taskId = id;
                return task;
            }).toList();
        }
        public java.util.List<?> getAllRootTaskInfosOnDisplay(int display) { return java.util.List.of(); }
    }

    @Test public void completeInventoryAndExactLookupReachBeyondTheObservationSample() throws Exception {
        var service = new CrowdedDisplay();
        var compat = FrameworkRuntime.current().windowingCompat();
        assertEquals(16, FrameworkTaskSnapshotSource.readArray(service, 7, 16, compat).length);
        var tasks = FrameworkTaskSnapshotSource.readInventory(service, 7, compat).tasks;
        assertEquals(257, tasks.length);
        for (int i = 0; i < tasks.length; i++) assertEquals(i, tasks[i].taskId);
        assertEquals(256, FrameworkTaskSnapshotSource.findTask(service, 7, 256).taskId);
        assertEquals(3, service.taskReads);
    }

    public static final class FakeTask {
        public final int taskId;

        FakeTask(final int taskId) {
            this.taskId = taskId;
        }
    }

    public static final class FakeRootTask {
        public final int taskId;
        public final int[] childTaskIds;

        FakeRootTask(final int taskId, final int... childTaskIds) {
            this.taskId = taskId;
            this.childTaskIds = childTaskIds;
        }
    }
}
