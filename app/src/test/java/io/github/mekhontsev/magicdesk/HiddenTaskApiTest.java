package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.os.Bundle;

import java.lang.reflect.InvocationTargetException;
import java.util.List;

import org.junit.Test;

public final class HiddenTaskApiTest {
    @Test
    public void structuralRootIdentityAndEmptinessDoNotGuessMissingState() throws Exception {
        final EmptyRoot task = new EmptyRoot();
        final android.os.IBinder cookie = new android.os.Binder();
        task.launchCookies = List.of(cookie);
        final EmptyRoot other = new EmptyRoot();
        other.launchCookies = List.of(new android.os.Binder());
        assertSame(task, HiddenTaskApi.findByLaunchCookie(List.of(other, task), cookie));
        assertNull(HiddenTaskApi.findByLaunchCookie(List.of(other), cookie));
        assertTrue(HiddenTaskApi.hasTaskLaunchCookie(task, cookie));
        assertFalse(HiddenTaskApi.hasTaskLaunchCookie(task, new android.os.Binder()));
        assertTrue(HiddenTaskApi.isEmptyTask(task));
        task.numActivities = 1;
        assertFalse(HiddenTaskApi.isEmptyTask(task));
        assertThrows(NoSuchFieldException.class, () -> HiddenTaskApi.isEmptyTask(new Object()));
    }

    public static final class EmptyRoot {
        public List<android.os.IBinder> launchCookies;
        public int numActivities;
        public android.content.ComponentName baseActivity;
        public android.content.ComponentName topActivity;
    }

    @Test
    public void taskQueriesOmitExtrasWithoutFilteringHiddenTasks() throws Exception {
        final TaskQueryService service = new TaskQueryService();
        assertSame(service.tasks, HiddenTaskApi.getTasks(service, 3, 16));
        assertEquals(3, service.displayId);
        assertEquals(16, service.limit);
        assertFalse(service.filterOnlyVisibleRecents);
        assertFalse(service.keepIntentExtra);

        assertSame(service.tasks, HiddenTaskApi.getTasks(service, 0));
        assertEquals(0, service.displayId);
        assertEquals(Integer.MAX_VALUE, service.limit);
        assertFalse(service.keepIntentExtra);

        assertSame(service.tasks, HiddenTaskApi.getAllTasks(service));
        assertEquals(-1, service.displayId);
        assertEquals(Integer.MAX_VALUE, service.limit);
        assertFalse(service.filterOnlyVisibleRecents);
        assertFalse(service.keepIntentExtra);
    }

    public static final class RootResults {
        Object roots;
        public Object getAllRootTaskInfos() { return roots; }
        public Object getAllRootTaskInfosOnDisplay(int display) { return roots; }
    }

    public static final class DisplayTask {
        public final int taskId, displayId;
        DisplayTask(int taskId, int displayId) { this.taskId = taskId; this.displayId = displayId; }
    }

    public static final class Stack {
        public final int stackId = 40;
        public final int[] taskIds = {22, 23};
    }

    public static class Android11 {
        final List<?> tasks = List.of(new DisplayTask(1, 0), new DisplayTask(22, 7), new DisplayTask(23, 7));
        int calls, limit;
        public List<?> getTasks(int max) {
            calls++;
            limit = max;
            return tasks.subList(0, Math.min(max, tasks.size()));
        }
        public List<?> getAllStackInfosOnDisplay(int display) {
            assertEquals(7, display);
            return List.of(new Stack());
        }
        public List<?> getAllStackInfos() { return List.of(new Stack()); }
    }

    public static class Android12 extends Android11 {
        boolean usedThree;
        public List<?> getTasks(int max, boolean recents, boolean extras) {
            assertFalse(recents);
            assertFalse(extras);
            usedThree = true;
            return super.getTasks(max);
        }
    }

    @Test public void backgroundWorkUsesOnlyObservedApplicationUids() throws Exception {
        class Legacy {
            public final int displayId = 7;
            public final android.content.pm.ActivityInfo topActivityInfo = new android.content.pm.ActivityInfo();
            Legacy(int uid) {
                topActivityInfo.applicationInfo = new android.content.pm.ApplicationInfo();
                topActivityInfo.applicationInfo.uid = uid;
            }
        }
        class Current extends Legacy {
            public final int effectiveUid = 10073;
            Current() { super(10074); }
        }
        var service = new Android11() {
            @Override public List<?> getTasks(int max) {
                return List.of(new Legacy(10072), new DisplayTask(2, 7), new Current(), new Legacy(2000));
            }
        };
        assertEquals(java.util.Set.of(10072, 10073, 10074),
                FrameworkTaskSnapshotSource.readApplicationUids(service, 7));
    }

    @Test public void globalTaskInventoryFiltersDisplayBeforeApplyingSampleLimit() throws Exception {
        for (Android11 service : List.of(new Android11(), new Android12())) {
            assertEquals(List.of(service.tasks.get(1)), HiddenTaskApi.getTasks(service, 7, 1));
            assertEquals(Integer.MAX_VALUE, service.limit);
            assertEquals(1, service.calls);
            assertEquals(List.of(service.tasks.get(0)), HiddenTaskApi.getTasks(service, -1, 1));
            assertEquals(1, service.limit);
            assertEquals(2, service.calls);
            if (service instanceof Android12 newer) assertTrue(newer.usedThree);
        }
    }

    @Test public void stackInventoryOnlySuppliesObservedHierarchy() throws Exception {
        var service = new Android11();
        for (int display : new int[]{7, -1}) {
            var roots = HiddenTaskApi.getRootTaskInfos(service, display);
            var ordered = FrameworkTaskSnapshotSource.orderByRootTaskHierarchy(service.tasks, roots);
            assertEquals(List.of(service.tasks.get(1), service.tasks.get(2), service.tasks.get(0)), ordered.tasks);
            assertEquals(Integer.valueOf(40), ordered.rootTaskIds.get(23));
            assertThrows(NoSuchFieldException.class, () -> HiddenTaskApi.getTaskToken(roots.get(0)));
        }
    }

    public static final class DeniedTasks extends Android12 {
        public List<?> getTasks(int max, boolean recents, boolean extras, int display) {
            throw new SecurityException();
        }
        public List<?> getAllRootTaskInfos() { throw new SecurityException(); }
    }

    @Test public void deniedTaskQueryNeverRetriesThroughAnOlderInterface() {
        var service = new DeniedTasks();
        assertThrows(InvocationTargetException.class, () -> HiddenTaskApi.getAllTasks(service));
        assertThrows(InvocationTargetException.class, () -> HiddenTaskApi.getRootTaskInfos(service, -1));
        assertEquals(0, service.calls);
    }

    @Test public void unavailableHierarchyIsNotAnEmptyDisplay() throws Exception {
        RootResults service = new RootResults();
        for (int display : new int[]{-1, 7}) {
            for (Object result : new Object[]{null, 0}) {
                service.roots = result;
                assertThrows(IllegalStateException.class, () -> FrameworkTaskSnapshotSource.readRoots(service, display));
            }
            service.roots = List.of();
            assertTrue(FrameworkTaskSnapshotSource.readRoots(service, display).isEmpty());
        }
    }

    public static final class TaskMutations {
        boolean result;
        int calls;
        public boolean removeTask(int id) { assertEquals(42, id); calls++; return result; }
    }

    public static final class UnknownMutations {
        int calls;
        public int removeTask(int id) { calls++; return 0; }
    }

    @Test public void taskRemovalPreservesRefusalAndRejectsUnknownAbiBeforeDispatch() throws Exception {
        TaskMutations service = new TaskMutations();
        assertFalse(HiddenTaskApi.removeTask(service, 42));
        service.result = true;
        assertTrue(HiddenTaskApi.removeTask(service, 42));
        assertEquals(2, service.calls);
        UnknownMutations unknown = new UnknownMutations();
        assertThrows(IllegalStateException.class, () -> HiddenTaskApi.removeTask(unknown, 42));
        assertEquals(0, unknown.calls);
    }

    @Test public void resizePreservesBothKnownAcknowledgementsWithoutRetry() throws Exception {
        RuntimeSourceFixture.verify("""
                public static class Rect {
                    boolean empty; Rect() {} Rect(Rect other) { empty = other.empty; }
                    boolean isEmpty() { return empty; }
                }
                static int getTaskId(Object task) { return (Integer)task; }
                public static class Ack {
                    boolean accepted; int calls;
                    public boolean resizeTask(int id, Rect bounds, int mode) {
                        check(id == 42 && mode == 0, "different request"); calls++; return accepted;
                    }
                }
                public static class NoAck {
                    int calls;
                    public void resizeTask(int id, Rect bounds, int mode) { calls++; }
                }
                public static class Unknown {
                    int calls;
                    public int resizeTask(int id, Rect bounds, int mode) { calls++; return 0; }
                }
                public static void verify() throws Exception {
                    Rect bounds = new Rect();
                    Ack service = new Ack();
                    try { resizeTaskBounds(service, 42, bounds); throw new AssertionError("refusal lost"); }
                    catch (IllegalStateException expected) {}
                    service.accepted = true;
                    resizeTaskBounds(service, 42, bounds);
                    check(service.calls == 2, "resize retried");
                    NoAck old = new NoAck(); resizeTaskBounds(old, 42, bounds);
                    check(old.calls == 1, "void request lost");
                    Unknown unknown = new Unknown();
                    try { resizeTaskBounds(unknown, 42, bounds); throw new AssertionError("unknown ABI accepted"); }
                    catch (IllegalStateException expected) {}
                    check(unknown.calls == 0, "dispatched unrecognized request");
                }
                """ + RuntimeSourceFixture.topLevelMethods("HiddenTaskApi", "resizeTaskBounds"));
    }

    @Test
    public void startsRecentsWithNullOptionsAndPreservesEveryIntegerResult() throws Exception {
        for (final int result : new int[] {0, 2, -96}) {
            final FakeService service = new FakeService(Integer.valueOf(result));
            assertEquals(result, HiddenTaskApi.startActivityFromRecents(service, 42));
            assertEquals(42, service.taskId);
            assertNull(service.options);
        }
    }

    @Test
    public void rejectsMissingOrNonIntegerResults() {
        for (final Object result : new Object[] {null, "0", Long.valueOf(0), Boolean.TRUE}) {
            assertThrows(IllegalStateException.class, () ->
                    HiddenTaskApi.startActivityFromRecents(new FakeService(result), 42));
        }
    }

    @Test
    public void missingMethodRemainsAReflectiveFailure() {
        assertThrows(NoSuchMethodException.class, () ->
                HiddenTaskApi.startActivityFromRecents(new Object(), 42));
    }

    @Test
    public void invocationFailureRetainsTheServiceCause() {
        final FailingService service = new FailingService();
        final InvocationTargetException error = assertThrows(InvocationTargetException.class,
                () -> HiddenTaskApi.startActivityFromRecents(service, 42));
        assertSame(service.failure, error.getCause());
    }

    @Test
    public void boundsReadersRejectUnavailableAndWrongTypeWithoutFallback() {
        for (final Object bounds : new Object[] {null, "bounds", Integer.valueOf(0)}) {
            final FakeTask task = new FakeTask(new FakeWindowConfiguration(bounds));
            assertThrows(IllegalStateException.class, () -> HiddenTaskApi.readBounds(task));
            assertThrows(IllegalStateException.class, () -> HiddenTaskApi.readMaxBounds(task));
        }
    }

    @Test
    public void boundsReadersPreserveMissingMemberFailures() {
        final FakeTask task = new FakeTask(new Object());
        assertThrows(NoSuchMethodException.class, () -> HiddenTaskApi.readBounds(task));
        assertThrows(NoSuchMethodException.class, () -> HiddenTaskApi.readMaxBounds(task));
    }

    @Test
    public void typedWindowValuesRetainFrameworkResults() throws Exception {
        FakeTask task = new FakeTask(new FakeWindowConfiguration(null));
        assertEquals(5, HiddenTaskApi.getTaskWindowingMode(task));
        assertEquals(2, HiddenTaskApi.getTaskActivityType(task));
    }

    @Test
    public void boundsReadersReturnIndependentCopiesOfTheSelectedBounds() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Rect {
                    int left;
                    Rect(int value) { left = value; }
                    Rect(Rect source) { left = source.left; }
                }
                public static class Windows {
                    Rect bounds = new Rect(10), max = new Rect(20);
                    public Rect getBounds() { return bounds; }
                    public Rect getMaxBounds() { return max; }
                }
                static Object getWindowConfiguration(Object task) { return task; }
                public static void verify() throws Exception {
                    check(Modifier.isPrivate(Fixture.class.getDeclaredMethod("getWindowConfigurationValue",
                            Object.class, String.class).getModifiers()), "raw configuration API must remain private");
                    Windows task = new Windows();
                    Rect bounds = readBounds(task), max = readMaxBounds(task);
                    check(bounds.left == 10 && max.left == 20, "wrong framework accessor");
                    bounds.left = max.left = 99;
                    check(task.bounds.left == 10 && task.max.left == 20, "caller changed framework bounds");
                }
                """ + RuntimeSourceFixture.topLevelMethods("HiddenTaskApi",
                "readBounds", "readMaxBounds", "readWindowConfigurationBounds", "getWindowConfigurationValue"));
    }

    @Test public void liveOwnershipInventoryCannotLoseTheTaskAfterTheSampleBoundary() throws Exception {
        final var service = new BusyDisplay();
        assertEquals(16, HiddenTaskApi.getTasks(service, 7, 16).size());
        assertSame(service.app, HiddenTaskApi.findTask(service, 7, 100));
        assertSame(service.app, new HiddenTaskApi.DisplayTasks(service, 7).find(100));
        assertTrue(HiddenTaskApi.getAllTasks(service).contains(service.app));
    }

    @Test public void recentsForExplicitProfileAreNotTruncatedAtTheSampleBoundary() throws Exception {
        var service = new RecentService();
        assertEquals(101, HiddenTaskApi.getRecentTasks(service, 10).size());
        assertEquals(10, service.userId);
        assertEquals(0, service.flags);
        assertThrows(IllegalArgumentException.class, () -> HiddenTaskApi.getRecentTasks(service, -1));
        assertEquals(1, service.calls);
    }

    public static final class RecentService {
        int userId, flags, calls, count;
        public RecentService getRecentTasks(int max, int flags, int userId) {
            calls++;
            this.userId = userId;
            this.flags = flags;
            count = Math.min(101, max);
            return this;
        }
        public List<?> getList() { return java.util.Collections.nCopies(count, "recent"); }
    }

    public static final class BusyDisplay {
        final LiveTask app = new LiveTask(100);
        final java.util.List<LiveTask> tasks = new java.util.ArrayList<>();
        BusyDisplay() {
            for (int id = 0; id < 100; id++) tasks.add(new LiveTask(id));
            tasks.add(app);
        }
        public List<?> getTasks(int limit, boolean visibleOnly, boolean extras, int display) {
            assertFalse(visibleOnly);
            assertFalse(extras);
            return tasks.subList(0, Math.min(limit, tasks.size()));
        }
    }

    public static final class LiveTask {
        public final int taskId;
        LiveTask(int taskId) { this.taskId = taskId; }
    }

    public static final class TaskQueryService {
        final List<Object> tasks = List.of(new Object());
        int displayId;
        int limit;
        boolean filterOnlyVisibleRecents = true;
        boolean keepIntentExtra = true;

        public List<?> getTasks(final int maxNum,
                final boolean filterOnlyVisibleRecents,
                final boolean keepIntentExtra, final int displayId) {
            this.limit = maxNum;
            this.filterOnlyVisibleRecents = filterOnlyVisibleRecents;
            this.keepIntentExtra = keepIntentExtra;
            this.displayId = displayId;
            return tasks;
        }
    }

    public static final class FakeTask {
        public final FakeConfiguration configuration;

        FakeTask(final Object windowConfiguration) {
            configuration = new FakeConfiguration(windowConfiguration);
        }
    }

    public static final class FakeConfiguration {
        public final Object windowConfiguration;

        FakeConfiguration(final Object windowConfiguration) {
            this.windowConfiguration = windowConfiguration;
        }
    }

    public static final class FakeWindowConfiguration {
        final Object bounds;

        FakeWindowConfiguration(final Object bounds) {
            this.bounds = bounds;
        }

        public Object getBounds() {
            return bounds;
        }

        public Object getMaxBounds() {
            return bounds;
        }

        public int getWindowingMode() {
            return 5;
        }

        public int getActivityType() {
            return 2;
        }
    }

    public static final class FakeService {
        final Object result;
        int taskId = -1;
        Bundle options;

        FakeService(final Object result) {
            this.result = result;
        }

        public Object startActivityFromRecents(final int taskId, final Bundle options) {
            this.taskId = taskId;
            this.options = options;
            return result;
        }
    }

    public static final class FailingService {
        final IllegalStateException failure = new IllegalStateException("service failed");

        public int startActivityFromRecents(final int taskId, final Bundle options) {
            throw failure;
        }
    }
}
