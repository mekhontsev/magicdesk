package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class FullscreenReservationRecoveryTest {
    @Test
    public void rejectedReparentCanRetirePositivelyEmptySlot() throws Exception {
        verify("""
                HiddenTaskApi.tasks.add(new Task(42, 0));
                f.discardStalePlaneRecords(f, 4);
                check(f.parked == 1 && f.mPlanes.isEmpty(), "verified empty reservation was not retired");
                check(f.mUnconfirmedPlanes.isEmpty(), "verified rejection poisons later reconciliation");
                """);
    }

    @Test
    public void goneTaskCanRetirePositivelyEmptySlot() throws Exception {
        verify("""
                f.discardStalePlaneRecords(f, 4);
                check(f.parked == 1 && f.mPlanes.isEmpty(), "gone task poisoned empty reservation");
                """);
    }

    @Test
    public void unknownTaskAreaDoesNotReleaseOrTransferTheReservation() throws Exception {
        verify("""
                HiddenTaskApi.tasks.add(new Task(42, -1));
                try { f.discardStalePlaneRecords(f, 4); }
                catch (IllegalStateException expected) {}
                check(f.parked == 0 && f.mPlanes.get(42) == plane, "unknown task area released its slot");
                check(f.mUnconfirmedPlanes.contains(plane), "unknown residency became confirmed");
                """);
    }

    @Test
    public void occupiedSlotRetainsActualOwner() throws Exception {
        verify("""
                HiddenTaskApi.tasks.add(new Task(42, 100));
                HiddenTaskApi.tasks.add(new Task(22, -1));
                f.discardStalePlaneRecords(f, 4);
                check(f.parked == 0 && f.mPlanes.get(42) == plane, "occupied plane ownership was lost");
                check(f.mUnconfirmedPlanes.isEmpty(), "observed residency remains unknown");
                """);
    }

    @Test
    public void possibleUnidentifiedChildPreventsRecyclingAnUnconfirmedSlot() throws Exception {
        verify("""
                HiddenTaskApi.tasks.add(new Task(22, -1));
                try { f.discardStalePlaneRecords(f, 4); }
                catch (IllegalStateException expected) {}
                check(f.parked == 0 && f.mPlanes.get(42) == plane, "potential child lost its reservation");
                check(f.mUnconfirmedPlanes.contains(plane), "partial child list confirmed the reservation");
                """);
    }

    @Test
    public void departureRequiresKnownDifferentArea() throws Exception {
        RuntimeSourceFixture.verify("""
                public static void verify() {
                    for (Integer area : new Integer[]{null, -1, 20, 0, 1}) {
                        boolean known = area != null && area >= 0;
                        check(observedMembership(area, 20, false) == (known && area != 20), "outside " + area);
                        check(observedMembership(area, 20, true) == (known && area == 20), "inside " + area);
                    }
                }
                """ + RuntimeSourceFixture.methods("ShellFullscreenTaskPlanes", "observedMembership"));
    }

    @Test
    public void onlyLiveFreeformInItsOwnConfirmedPlaneIsDetached() throws Exception {
        RuntimeSourceFixture.verify("""
                static final int WINDOWING_MODE_FULLSCREEN = 1, WINDOWING_MODE_FREEFORM = 5;
                final int mDisplayId = 4;
                final Object mService = this;
                final String TAG = "";
                record TaskDisplayAreaHandle(int featureId) {}
                final Map<Integer, TaskDisplayAreaHandle> mPlanes = Map.of(42, new TaskDisplayAreaHandle(20));
                final Set<TaskDisplayAreaHandle> mUnconfirmedPlanes = new HashSet<>();
                boolean ownsTask(int task) { return mPlanes.containsKey(task); }
                static class HiddenTaskApi {
                    static int reads, mode, area;
                    static Object requireTask(Object service, int display, int task)
                            throws ReflectiveOperationException { reads++; return service; }
                    static int getTaskWindowingMode(Object task) { return mode; }
                    static int getTaskDisplayAreaFeatureId(Object task) { return area; }
                }
                static class FrameworkWindowGeometry {
                    static FrameworkWindowGeometry capture(Object task) { return new FrameworkWindowGeometry(); }
                    Rect displayBounds() { return new Rect(); }
                }
                static class Rect { boolean isEmpty() { return false; } }
                static class DesktopTaskDensity { static final int UNCHANGED = -1; }
                static class Log { static void w(String tag, String message, Throwable error) {} }
                int restores;
                boolean restoreFreeform(Object service, int display, int task, Rect bounds, int dpi) {
                    restores++;
                    return true;
                }
                public static void verify() {
                    var f = new Fixture();
                    HiddenTaskApi.area = 20;
                    HiddenTaskApi.mode = 1;
                    f.onWindowingModeChanged(4, 42, 5);
                    check(f.restores == 0, "stale exit detached a fullscreen task");
                    HiddenTaskApi.mode = 5;
                    HiddenTaskApi.reads = 0;
                    f.onWindowingModeChanged(4, 42, 2);
                    f.onWindowingModeChanged(4, 43, 5);
                    f.onWindowingModeChanged(6, 42, 5);
                    f.mUnconfirmedPlanes.add(f.mPlanes.get(42));
                    f.onWindowingModeChanged(4, 42, 5);
                    check(HiddenTaskApi.reads == 0, "unowned, pending or PiP task queried");
                    f.mUnconfirmedPlanes.clear();
                    for (int area : new int[]{-1, 30}) {
                        HiddenTaskApi.area = area;
                        f.onWindowingModeChanged(4, 42, 5);
                    }
                    check(f.restores == 0, "wrong or unknown area detached");
                    HiddenTaskApi.area = 20;
                    f.onWindowingModeChanged(4, 42, 5);
                    check(f.restores == 1, "confirmed native freeform exit not detached");
                }
                """ + RuntimeSourceFixture.methods("ShellFullscreenTaskPlanes", "onWindowingModeChanged"));
    }

    @Test
    public void unavailableObservationDoesNotPublishFreeSlot() throws Exception {
        verify("""
                HiddenTaskApi.fail = true;
                try { f.discardStalePlaneRecords(f, 4); throw new AssertionError("failure expected"); }
                catch (ReflectiveOperationException expected) {}
                check(f.parked == 0 && f.mPlanes.get(42) == plane, "unknown observation lost owner");
                check(f.mUnconfirmedPlanes.contains(plane), "unknown observation became empty");
                """);
    }

    private static void verify(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("""
                record Task(int id, int feature) {}
                static class TaskDisplayAreaHandle { int featureId() { return 100; } }
                static class HiddenTaskApi {
                    static boolean fail;
                    static final List<Task> tasks = new ArrayList<>(List.of(new Task(10, 100)));
                    static List<Task> getTasks(Object service, int display) throws ReflectiveOperationException {
                        if (fail) throw new ReflectiveOperationException("unavailable"); return tasks;
                    }
                    static int getTaskId(Object task) { return ((Task) task).id; }
                    static int getTaskDisplayAreaFeatureId(Object task) { return ((Task) task).feature; }
                }
                final Map<Integer, TaskDisplayAreaHandle> mPlanes = new LinkedHashMap<>();
                final Map<Integer, Float> mRestoreScales = new LinkedHashMap<>();
                final Map<TaskDisplayAreaHandle, Integer> mPlaneAnchorTaskIds = new LinkedHashMap<>();
                final Set<TaskDisplayAreaHandle> mUnconfirmedPlanes = new LinkedHashSet<>();
                final List<Integer> mPlaneOrder = new ArrayList<>();
                int parked;
                void removeTask(Object service, int id) { mPlanes.remove(id); parked++; }
                void parkPlane(Object service, TaskDisplayAreaHandle plane) { parked++; }
                public static void verify() throws Exception {
                    Fixture f = new Fixture(); TaskDisplayAreaHandle plane = new TaskDisplayAreaHandle();
                    f.mPlanes.put(42, plane); f.mPlaneAnchorTaskIds.put(plane, 10); f.mUnconfirmedPlanes.add(plane);
                """ + scenario + "}\n" + RuntimeSourceFixture.methods(
                "ShellFullscreenTaskPlanes", "discardStalePlaneRecords",
                "retainObservedPlaneChildren", "retirePlaneRecord"));
    }
}
