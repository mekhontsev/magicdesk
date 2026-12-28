package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class FullscreenReservationRegressionTest {
    @Test public void parkedPlaneParticipatesInTheFinalSurfaceCommit() throws Exception {
        RuntimeSourceFixture.verify("""
                static class TaskDisplayAreaHandle { Object token() { return this; } int featureId() { return 50; } }
                static final String TAG = "test";
                static class Log { static void w(String tag, String message, Throwable error) {} }
                static class FrameworkWindowingApi {
                    Object newTransaction() { return this; }
                    Class<?> transactionClass() { return Object.class; }
                    void setFocusable(Object tx, Object token, boolean focusable) { check(!focusable, "idle plane eligible"); }
                    void reorder(Object tx, Object token, boolean top) { check(!top, "idle plane raised"); }
                }
                static class FrameworkRuntime {
                    static FrameworkRuntime current() { return new FrameworkRuntime(); }
                    FrameworkWindowingApi windowing() { return new FrameworkWindowingApi(); }
                }
                static class ShellWindowTransitionExecutor {
                    static boolean committed;
                    static void applySynchronized(Object service, Class<?> type, Object tx) { committed = true; }
                }
                final Set<TaskDisplayAreaHandle> mUnconfirmedPlanes = new HashSet<>();
                final List<TaskDisplayAreaHandle> mAvailablePlanes = new ArrayList<>();
                final Map<Integer, Integer> mCommittedPlaneLayers = Map.of(42, 1);
                final Map<Integer, TaskDisplayAreaHandle> mPlanes = new HashMap<>();
                final Map<Integer, Float> mRestoreScales = new HashMap<>();
                final List<Integer> mPlaneOrder = new ArrayList<>();
                final int mDisplayId = 7;
                final TaskDisplayAreaHandle idle = new TaskDisplayAreaHandle();
                int surfaceCommits;
                List<Integer> children = List.of();
                List<Integer> unexpectedPlaneChildren(Object service, int display, TaskDisplayAreaHandle plane) {
                    return children;
                }
                void applySurfaceLayers(Map<Integer, Integer> layers, Map<Integer, TaskDisplayAreaHandle> planes) {
                    check(ShellWindowTransitionExecutor.committed, "surfaces preceded hierarchy commit");
                    check(mAvailablePlanes.contains(idle), "newly idle plane omitted from final composition");
                    check(layers.get(42) == 1, "retained foreground was demoted");
                    surfaceCommits++;
                }
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    f.mUnconfirmedPlanes.add(f.idle);
                    try { f.parkPlane(f, f.idle); throw new AssertionError("unconfirmed slot accepted"); }
                    catch (IllegalStateException expected) { }
                    check(f.mAvailablePlanes.isEmpty(), "unconfirmed slot published as free");
                    f.mUnconfirmedPlanes.clear();
                    f.parkPlane(f, f.idle);
                    check(f.surfaceCommits == 1 && f.mAvailablePlanes.size() == 1, "parking did not commit once");
                    f.parkPlane(f, f.idle);
                    check(f.mAvailablePlanes.size() == 1, "duplicate free slot published");

                    Fixture close = new Fixture();
                    ShellWindowTransitionExecutor.committed = false;
                    close.mPlanes.put(9, close.idle);
                    close.children = List.of(12);
                    close.releasePlane(close, 9, true);
                    check(close.mAvailablePlanes.isEmpty() && close.mPlanes.get(12) == close.idle,
                            "a surviving child lost its plane");
                    close.children = List.of();
                    close.releasePlane(close, 12, true);
                    close.releasePlane(close, 12);
                    check(close.mAvailablePlanes.equals(List.of(close.idle)), "closed plane not released exactly once");
                    check(!ShellWindowTransitionExecutor.committed && close.surfaceCommits == 0,
                            "handoff already lowered the plane; successor owns final composition");
                }
                """ + RuntimeSourceFixture.methods("ShellFullscreenTaskPlanes", "parkPlane", "releasePlane",
                        "requireEmptyPlane", "retainObservedPlaneChildren", "retirePlaneRecord"));
    }

    @Test
    public void failedLaunchDoesNotDeleteReturnedExistingTask() throws Exception {
        verifyCleanup("""
                f.mPlanes.put(42, plane);
                HiddenTaskApi.children.add(42);
                f.cleanupFailedLaunch(f, 4, 42, plane);
                check(HiddenTaskApi.removed.isEmpty(), "outer cleanup deleted returned task without provenance");
                check(f.mPlanes.get(42) == plane, "live plane ownership was lost");
                check(f.parked == 0, "occupied plane was parked");
                """);
    }

    @Test
    public void failedStarterDoesNotDeleteUnknownPlaneChild() throws Exception {
        verifyCleanup("""
                HiddenTaskApi.children.add(42);
                f.cleanupFailedLaunch(f, 4, -1, plane);
                check(HiddenTaskApi.removed.isEmpty(), "outer cleanup deleted unknown task without provenance");
                check(f.parked == 0, "occupied plane was parked");
                check(f.mPlanes.get(42) == plane, "observed residency was not retained");
                """);
    }

    @Test
    public void emptyFailedLaunchSlotIsReclaimed() throws Exception {
        verifyCleanup("""
                f.cleanupFailedLaunch(f, 4, -1, plane);
                check(f.parked == 1, "empty slot was not reclaimed");
                check(HiddenTaskApi.removed.isEmpty(), "cleanup attempted task deletion");
                """);
    }

    @Test
    public void retiringARecordDoesNotPublishAReusableSlot() throws Exception {
        RuntimeSourceFixture.verify("""
                static class TaskDisplayAreaHandle {}
                final Map<Integer, TaskDisplayAreaHandle> mPlanes = new LinkedHashMap<>();
                final Map<Integer, Float> mRestoreScales = new LinkedHashMap<>();
                final List<TaskDisplayAreaHandle> mAvailablePlanes = new ArrayList<>();
                final List<Integer> mPlaneOrder = new ArrayList<>();
                public static void verify() {
                    Fixture f = new Fixture();
                    TaskDisplayAreaHandle plane = new TaskDisplayAreaHandle();
                    f.mPlanes.put(42, plane);
                    f.mRestoreScales.put(42, .55f);
                    check(f.retirePlaneRecord(42) == plane, "wrong retired plane");
                    check(f.mRestoreScales.isEmpty(), "retired residency retained its scale");
                    check(f.mAvailablePlanes.isEmpty(), "record retirement published unchecked plane as free");
                }
                """ + RuntimeSourceFixture.methods("ShellFullscreenTaskPlanes", "retirePlaneRecord"));
    }

    private static void verifyCleanup(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("""
                static class TaskDisplayAreaHandle { int featureId() { return 100; } }
                static class HiddenTaskApi {
                    static final List<Integer> children = new ArrayList<>();
                    static final List<Integer> removed = new ArrayList<>();
                    static void removeTask(Object service, int task) throws ReflectiveOperationException { removed.add(task); children.remove(Integer.valueOf(task)); }
                    static Object findTask(Object service, int display, int task) throws ReflectiveOperationException { return children.contains(task) ? task : null; }
                }
                static class Log { static void w(String tag, String message) {} static void w(String tag, String message, Throwable error) {} }
                static class BoundedStateAwaiter {
                    enum Reason { TASK_REMOVAL }
                    interface Query<T> { T get() throws ReflectiveOperationException; }
                    static <T> T awaitFramework(Reason r, long timeout, long interval, Query<T> query, java.util.function.Predicate<T> done) throws ReflectiveOperationException { return query.get(); }
                }
                static final String TAG = "test";
                static final long FAILED_LAUNCH_REMOVAL_TIMEOUT_MILLIS = 1000, FAILED_LAUNCH_REMOVAL_POLL_MILLIS = 25;
                final Map<Integer, TaskDisplayAreaHandle> mPlanes = new LinkedHashMap<>();
                final Map<Integer, Float> mRestoreScales = new LinkedHashMap<>();
                final List<Integer> mPlaneOrder = new ArrayList<>();
                final List<TaskDisplayAreaHandle> mAvailablePlanes = new ArrayList<>();
                int parked;
                List<Integer> unexpectedPlaneChildren(Object service, int display, TaskDisplayAreaHandle plane) throws ReflectiveOperationException { return new ArrayList<>(HiddenTaskApi.children); }
                void parkPlane(Object service, TaskDisplayAreaHandle plane) throws ReflectiveOperationException { parked++; }
                void releasePlane(Object service, int task) { mPlanes.remove(task); parked++; }
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    TaskDisplayAreaHandle plane = new TaskDisplayAreaHandle();
                """ + scenario + "}\n" + RuntimeSourceFixture.methods(
                "ShellFullscreenTaskPlanes", "cleanupFailedLaunch", "retainObservedPlaneChildren",
                "retirePlaneRecord"));
    }
}
