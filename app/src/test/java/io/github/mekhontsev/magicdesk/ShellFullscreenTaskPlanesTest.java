package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public final class ShellFullscreenTaskPlanesTest {
    @Test
    public void visibleFullscreenBackgroundRemainsEligibleBelowFreeform() throws Exception {
        verifyPlaneFocusability("""
                addPlaneFocusabilityOperations(service, 4, api, transaction, planes, 30,
                        new MixedStackOrder(30, 99, 20, new int[] {30}, false));
                check(api.calls.equals(List.of("20:true", "10:false", "top:task10")),
                        "freeform activation disabled its visible fullscreen background: "
                                + api.calls);
                """);
    }

    @Test
    public void homeBackedFreeformDoesNotEnableConcealedFullscreenPeers() throws Exception {
        verifyPlaneFocusability("""
                addPlaneFocusabilityOperations(service, 4, api, transaction, planes, 30,
                        new MixedStackOrder(30, 99, -1, new int[] {30}, false));
                check(api.calls.equals(List.of("10:false", "top:task10", "20:false", "top:task20")),
                        "freeform above HOME enabled a concealed fullscreen task: " + api.calls);
                """);
    }

    @Test
    public void fullscreenSelectionEnablesDestinationBeforeDisablingPeers() throws Exception {
        verifyPlaneFocusability("""
                addPlaneFocusabilityOperations(service, 4, api, transaction, planes, 20, null);
                check(api.calls.equals(List.of("20:true", "10:false", "top:task10")),
                        "fullscreen selection lost destination-first eligibility: " + api.calls);
                api.calls.clear();
                addPlaneFocusabilityOperations(service, 4, api, transaction, planes, 10,
                        new MixedStackOrder(10, 99, 10, new int[] {30}, true));
                check(api.calls.equals(List.of("10:true", "20:false", "top:task20")),
                        "mixed activation enabled a covered fullscreen peer: " + api.calls);
                """);
    }

    @Test
    public void onlyAResidentInsideItsPlaneIsReasserted() throws Exception {
        verifyPlaneFocusability("""
                // Task 20 enters its plane later in the same transaction; it is still in the
                // workspace, where its plane has recorded no preference for it.
                HiddenTaskApi.tasks.put(20, 1);
                addPlaneFocusabilityOperations(service, 4, api, transaction, planes, 30,
                        new MixedStackOrder(30, 99, -1, new int[] {30}, false));
                check(api.calls.equals(List.of("10:false", "top:task10", "20:false")),
                        "a task outside its plane was moved: " + api.calls);
                api.calls.clear();
                // A task that is gone leaves its plane without a preference as well.
                HiddenTaskApi.tasks.remove(10);
                HiddenTaskApi.tasks.remove(20);
                addPlaneFocusabilityOperations(service, 4, api, transaction, planes, 30,
                        new MixedStackOrder(30, 99, -1, new int[] {30}, false));
                check(api.calls.equals(List.of("10:false", "20:false")),
                        "a missing task was moved: " + api.calls);
                """);
    }

    @Test
    public void selectingTheOnlyPlaneReadsNoTasks() throws Exception {
        verifyPlaneFocusability("""
                planes.remove(10);
                addPlaneFocusabilityOperations(service, 4, api, transaction, planes, 20, null);
                check(api.calls.equals(List.of("20:true")) && HiddenTaskApi.reads == 0,
                        "an eligible plane alone read tasks or changed order: " + api.calls);
                """);
    }

    private static final String PLANE_FOCUS_STUBS = """
            static class TaskDisplayAreaHandle {
                final int id;
                TaskDisplayAreaHandle(int id) { this.id = id; }
                Object token() { return id; }
                int featureId() { return id; }
            }
            static class FrameworkWindowingApi {
                final List<String> calls = new ArrayList<>();
                Class<?> transactionClass() { return Object.class; }
                Object newTransaction() { return new Object(); }
                void setFocusable(Object transaction, Object token, boolean value) {
                    calls.add(token + ":" + value);
                }
                void reorder(Object transaction, Object token, boolean top) {
                    calls.add((top ? "top:" : "bottom:") + token);
                }
                void reorder(Object transaction, Object token, boolean top, boolean parents) {
                    calls.add((top ? "top:" : "bottom:") + token + (parents ? " with parents" : ""));
                }
            }
            /** Plane residents inside their planes: a plane's feature id is its task's id. */
            static class HiddenTaskApi {
                static final Map<Integer, Integer> tasks = new LinkedHashMap<>(Map.of(10, 10, 20, 20, 30, 1));
                static int reads;
                static List<Integer> getTasks(Object service, int displayId) {
                    check(displayId == 4, "tasks of another display");
                    reads++;
                    return new ArrayList<>(tasks.keySet());
                }
                static int getTaskId(Object task) { return (Integer) task; }
                static int getTaskDisplayAreaFeatureId(Object task) { return tasks.get(task); }
                static Object getTaskToken(Object task) { return "task" + task; }
                static Object requireTaskToken(Object service, int displayId, int taskId) {
                    check(tasks.containsKey(taskId), "task " + taskId + " is gone");
                    return "task" + taskId;
                }
                /** One preparation phase's read of the display's tasks. */
                static class DisplayTasks {
                    final Object service;
                    final int displayId;
                    List<Integer> all;
                    DisplayTasks(Object service, int displayId) {
                        this.service = service;
                        this.displayId = displayId;
                    }
                    List<Integer> all() {
                        if (all == null) all = getTasks(service, displayId);
                        return all;
                    }
                    Object token(int id) { return requireTaskToken(service, displayId, id); }
                }
            }
            """;

    private static void verifyPlaneFocusability(final String scenario) throws Exception {
        RuntimeSourceFixture.verify(PLANE_FOCUS_STUBS + """
                public static void verify() throws Exception {
                    final Object service = new Object();
                    final FrameworkWindowingApi api = new FrameworkWindowingApi();
                    final Object transaction = new Object();
                    final Map<Integer, TaskDisplayAreaHandle> planes = new LinkedHashMap<>();
                    planes.put(10, new TaskDisplayAreaHandle(10));
                    planes.put(20, new TaskDisplayAreaHandle(20));
                """ + scenario + "}\n"
                + RuntimeSourceFixture.nestedClass("ShellFullscreenTaskPlanes", "MixedStackOrder")
                + RuntimeSourceFixture.methods("ShellFullscreenTaskPlanes",
                        "addPlaneFocusabilityOperations", "withdrawPlaneFocus", "residentTokens"));
    }

    @Test
    public void showingTheDesktopWithdrawsEveryPlaneWithItsResident() throws Exception {
        RuntimeSourceFixture.verify(PLANE_FOCUS_STUBS + """
                static final String TAG = "test";
                static final FrameworkWindowingApi API = new FrameworkWindowingApi();
                static class FrameworkRuntime {
                    static FrameworkRuntime current() { return new FrameworkRuntime(); }
                    FrameworkWindowingApi windowing() { return API; }
                }
                static class ShellWindowTransitionExecutor {
                    static int submissions;
                    static void applyAtomic(Object service, Class<?> type, Object transaction) {
                        submissions++;
                    }
                }
                static class Log { static void i(String tag, String message) {} }
                final Map<Integer, TaskDisplayAreaHandle> mPlanes = new LinkedHashMap<>();
                final List<Integer> mPlaneOrder = new ArrayList<>();
                int surfaces;
                void applySurfaceOrderBelowWorkspace(List<Integer> order,
                        Map<Integer, TaskDisplayAreaHandle> planes) {
                    surfaces++;
                }
                public static void verify() throws Exception {
                    final Fixture f = new Fixture();
                    f.mPlanes.put(10, new TaskDisplayAreaHandle(10));
                    f.mPlanes.put(20, new TaskDisplayAreaHandle(20));
                    f.mPlaneOrder.addAll(List.of(10, 20));
                    // HOME is task 99, and window 30 is the only window on the desktop.
                    HiddenTaskApi.tasks.put(99, 1);
                    final Object service = new Object();
                    f.focusDesktopHost(service, 4, 99, new int[] {30, 20, 99},
                            new HiddenTaskApi.DisplayTasks(service, 4));
                    check(API.calls.equals(List.of(
                                    "20:false", "top:task20", "bottom:20",
                                    "10:false", "top:task10", "bottom:10",
                                    "bottom:task30", "top:task99 with parents")),
                            "show desktop left a plane's focus preference: " + API.calls);
                    check(ShellWindowTransitionExecutor.submissions == 1 && f.surfaces == 1,
                            "show desktop was not one transaction with its surface order");
                }
                """ + RuntimeSourceFixture.methods("ShellFullscreenTaskPlanes",
                        "focusDesktopHost", "withdrawPlaneFocus", "residentTokens",
                        "planeBottomReorderOrder", "toIntArray"));
    }

    @Test
    public void teardownRemovesOnlyIdentifiedAnchorsNoLongerNeededByTheirPlane() throws Exception {
        RuntimeSourceFixture.verify("""
                static final String TAG = "test";
                record TaskDisplayAreaHandle(int featureId, boolean isClosed) {}
                record Task(int id, int feature, boolean anchor) {}
                static class FrameworkUserApi { static int processUserId() { return 10; } }
                static class HiddenTaskApi {
                    static List<Task> running = List.of(), recents = List.of();
                    static int recentReads;
                    static List<Task> getAllTasks(Object service) throws ReflectiveOperationException { return running; }
                    static List<Task> getRecentTasksIncludingExcluded(Object service, int user) {
                        check(user == 10, "wrong Recents profile"); recentReads++; return recents;
                    }
                    static int getTaskUserId(Object task) { return ((Task)task).id == 8 ? 0 : 10; }
                    static int getTaskId(Object task) { return ((Task)task).id; }
                    static int getTaskDisplayAreaFeatureId(Object task) { return ((Task)task).feature; }
                    static boolean getTaskComponent(Object task) { return ((Task)task).anchor; }
                }
                static class TaskAreaBackstopActivity { static boolean isBackstopComponent(boolean value) { return value; } }
                static class Log { static void w(String tag,String text,Exception... error) {} }
                static class TaskControlCommand {
                    static List<Integer> removed = new ArrayList<>();
                    static boolean removeTask(Object service,int id) throws ReflectiveOperationException { return removed.add(id); }
                }
                public static void verify() {
                    Map<TaskDisplayAreaHandle,Integer> owned = new LinkedHashMap<>();
                    for (int id=1; id<=7; id++) owned.put(new TaskDisplayAreaHandle(100+id,id<=3),id);
                    owned.put(new TaskDisplayAreaHandle(108,true),8);
                    HiddenTaskApi.running = List.of(new Task(2,102,false),new Task(4,104,true),
                            new Task(5,1,true),new Task(7,-1,true));
                    HiddenTaskApi.recents = List.of(new Task(1,101,true),new Task(2,102,true),
                            new Task(3,103,false),new Task(4,104,true),new Task(6,106,true),new Task(8,108,true));
                    removeRetiredAnchors(new Object(),owned);
                    check(TaskControlCommand.removed.equals(List.of(5,1)), "wrong tasks removed: "+TaskControlCommand.removed);
                    removeRetiredAnchors(new Object(),Map.of(new TaskDisplayAreaHandle(104,false),4));
                    check(HiddenTaskApi.recentReads==1,"read Recents unnecessarily");
                }
                """ + RuntimeSourceFixture.methods("ShellFullscreenTaskPlanes","removeRetiredAnchors","removeMatchingAnchor"));
    }

    @Test
    public void createsAnchorBeforePublishingAnOrganizerPlane() throws Exception {
        final String source = RuntimeSourceFixture.methods("ShellFullscreenTaskPlanes", "acquirePlane");
        final int launch = source.indexOf(".launchFullscreenTaskBehind(");
        final int create = source.indexOf("TaskDisplayAreaHandle.createWithSurface(");
        final int populate = source.indexOf("windowing.reparent(populate, anchorToken, plane.token()");
        final int commit = source.indexOf("windowing.transactionClass(), populate)");
        final int publish = source.indexOf("mLaunchGuard.add(");
        org.junit.Assert.assertTrue(launch >= 0 && launch < create && create < populate
                && populate < commit && commit < publish);
    }

    @Test
    public void staleAnchorFocusCannotUndoALaterApplicationSelection() throws Exception {
        verifyAnchorRecovery("""
                snapshot = new FrameworkTaskSnapshot(false);
                check(recoverAnchorFocus(new Object(), 10, null), "owned anchor not recognized");
                check(recoveries == 0, "stale callback changed selection");
                snapshot = null;
                check(recoverAnchorFocus(new Object(), 10, null), "removed anchor not recognized");
                check(recoveries == 0, "removed anchor changed selection");
                """);
    }

    @Test
    public void currentAnchorFocusStillRecoversThroughThePlaneOwner() throws Exception {
        verifyAnchorRecovery("""
                snapshot = new FrameworkTaskSnapshot(true);
                check(recoverAnchorFocus(new Object(), 10, null), "owned anchor not recognized");
                check(recoveries == 1, "current anchor did not recover");
                check(!recoverAnchorFocus(new Object(), 11, null), "unowned anchor accepted");
                check(recoveries == 1, "unowned anchor changed selection");
                """);
    }

    private static void verifyAnchorRecovery(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("""
                static final String TAG = "test";
                static int mDisplayId = 4, recoveries;
                static FrameworkTaskSnapshot snapshot;
                static class TaskDisplayAreaHandle {}
                static class ShellDesktopTaskOwnership {}
                static class FrameworkTaskSnapshot {
                    final boolean focused;
                    FrameworkTaskSnapshot(boolean focused) { this.focused = focused; }
                }
                static class FrameworkTaskSnapshotSource {
                    static FrameworkTaskSnapshot findTask(Object service, int displayId, int taskId)
                            throws ReflectiveOperationException {
                        check(displayId == 4 && taskId == 10, "wrong observation identity");
                        return snapshot;
                    }
                }
                static class Log {
                    static void w(String tag, String message) {}
                    static void w(String tag, String message, Throwable error) {
                        throw new AssertionError(error);
                    }
                }
                TaskDisplayAreaHandle findAnchorPlane(int taskId) {
                    return taskId == 10 ? new TaskDisplayAreaHandle() : null;
                }
                int findPlaneTaskId(TaskDisplayAreaHandle plane) { return 20; }
                int findRemovalFocusTarget(Object service, int display, int task,
                        ShellDesktopTaskOwnership ownership) { return 30; }
                void applyPlaneExitFocus(Object service, int display,
                        TaskDisplayAreaHandle plane, int successor) {
                    check(successor == 30, "wrong successor"); recoveries++;
                }
                public static void verify() throws Exception { new Fixture().scenario(); }
                void scenario() throws Exception {
                """ + scenario + "}\n" + RuntimeSourceFixture.methods(
                        "ShellFullscreenTaskPlanes", "recoverAnchorFocus"));
    }

    @Test
    public void closingForemostPlaneRecoversPrematureHomeSelection() {
        assertEquals(true, ShellFullscreenTaskPlanes.shouldRecoverRemovalFromHome(
                11, 99, 4, Map.of(10, 1, 11, 2), planeIds(10, 11), false,
                Arrays.asList(task(99, 1), task(10, 1))));
    }

    @Test
    public void closingBackgroundPlaneCannotReclaimFocus() {
        assertEquals(false, ShellFullscreenTaskPlanes.shouldRecoverRemovalFromHome(
                10, 99, 4, Map.of(10, 1, 11, 2), planeIds(10, 11), false,
                Arrays.asList(task(99, 1), task(11, 1))));
    }

    @Test
    public void removalKeepsAnAlreadyExposedApplication() {
        for (final int mode : new int[]{1, 5}) {
            assertEquals(false, ShellFullscreenTaskPlanes.shouldRecoverRemovalFromHome(
                    11, 99, 4, Map.of(10, 1, 11, 2), planeIds(10, 11), false,
                    Arrays.asList(task(20, mode), task(99, 1), task(10, 1))));
        }
    }

    @Test
    public void removalDoesNotUndoExplicitDesktopPresentation() {
        assertEquals(false, ShellFullscreenTaskPlanes.shouldRecoverRemovalFromHome(
                11, 99, 4, Map.of(10, 1, 11, 2), planeIds(10, 11), true,
                Arrays.asList(task(99, 1), task(10, 1))));
        assertEquals(false, ShellFullscreenTaskPlanes.shouldRecoverRemovalFromHome(
                11, 99, 4, Map.of(10, -2, 11, -1), planeIds(10, 11), false,
                Arrays.asList(task(99, 1), task(10, 1))));
    }

    @Test
    public void removalRequiresKnownCompositionAndCurrentHome() {
        assertEquals(false, ShellFullscreenTaskPlanes.shouldRecoverRemovalFromHome(
                11, 99, 4, Map.of(), planeIds(10, 11), false,
                Arrays.asList(task(99, 1), task(10, 1))));
        assertEquals(false, ShellFullscreenTaskPlanes.shouldRecoverRemovalFromHome(
                11, 99, 4, Map.of(11, 2), planeIds(10), false,
                Arrays.asList(task(99, 1), task(10, 1))));
        assertEquals(false, ShellFullscreenTaskPlanes.shouldRecoverRemovalFromHome(
                11, 99, 4, Map.of(11, 2), planeIds(11), false, Collections.emptyList()));
        assertEquals(false, ShellFullscreenTaskPlanes.shouldRecoverRemovalFromHome(
                11, 99, 0, Map.of(11, 2), planeIds(11), false,
                Arrays.asList(task(99, 1), task(10, 1))));
    }

    @Test
    public void removalIgnoresRetiredLayersAndItsOwnClosingSurface() {
        assertEquals(true, ShellFullscreenTaskPlanes.shouldRecoverRemovalFromHome(
                11, 99, 4, Map.of(10, 1, 11, 2, 12, 3), planeIds(10, 11), false,
                Arrays.asList(task(11, 1), task(99, 1), task(10, 1))));
    }

    @Test
    public void freeformRestoreRetainsComposedFullscreenBackgroundBelowHomeInHierarchy() {
        assertEquals(11, ShellFullscreenTaskPlanes.composedFullscreenBackground(
                -1, Arrays.asList(10, 11), false));
    }

    @Test
    public void explicitDesktopPresentationDoesNotRestoreCoveredPlanes() {
        assertEquals(-1, ShellFullscreenTaskPlanes.composedFullscreenBackground(
                -1, Arrays.asList(10, 11), true));
    }

    @Test
    public void foregroundFullscreenHierarchyTakesPrecedenceOverPreviousComposition() {
        assertEquals(12, ShellFullscreenTaskPlanes.composedFullscreenBackground(
                12, Arrays.asList(10, 11), true));
    }

    @Test
    public void lastPlaneReleaseReturnsToDesktopBackground() {
        assertEquals(-1, ShellFullscreenTaskPlanes.composedFullscreenBackground(
                -1, Collections.emptyList(), false));
    }

    @Test
    public void appendsRequestedStackAboveEveryFullscreenPlane() {
        assertArrayEquals(
                new int[]{1, 2, 3},
                ShellFullscreenTaskPlanes.completeStableOrder(
                        Arrays.asList(1, 2),
                        new int[]{3},
                        planeIds(1, 2)));
    }

    @Test
    public void movesRequestedFullscreenTaskWithoutDuplicatingIt() {
        assertArrayEquals(
                new int[]{1, 3, 2},
                ShellFullscreenTaskPlanes.completeStableOrder(
                        Arrays.asList(1, 2, 3),
                        new int[]{2},
                        planeIds(1, 2, 3)));
    }

    @Test
    public void preservesExplicitDemotionOrder() {
        assertArrayEquals(
                new int[]{3, 1, 2, 4},
                ShellFullscreenTaskPlanes.completeStableOrder(
                        Arrays.asList(3, 1, 2),
                        new int[]{2, 1, 4},
                        planeIds(1, 2, 3)));
    }

    @Test
    public void chainsRapidFocusChangesFromCommittedPlaneOrder() {
        final Set<Integer> planes = planeIds(1, 2, 3);
        final int[] first = ShellFullscreenTaskPlanes.completeStableOrder(
                Arrays.asList(1, 2, 3), new int[]{2, 3, 1}, planes);
        final int[] second = ShellFullscreenTaskPlanes.completeStableOrder(
                asList(first), new int[]{3, 1, 2}, planes);
        final int[] third = ShellFullscreenTaskPlanes.completeStableOrder(
                asList(second), new int[]{2, 1, 3}, planes);

        assertArrayEquals(new int[]{2, 3, 1}, first);
        assertArrayEquals(new int[]{3, 1, 2}, second);
        assertArrayEquals(new int[]{1, 2, 3}, third);
    }

    @Test
    public void ordersPlaneSurfacesAroundOrdinaryWorkspaceTasks() {
        final Map<Integer, Integer> expected = new LinkedHashMap<>();
        expected.put(Integer.valueOf(10), Integer.valueOf(1));
        expected.put(Integer.valueOf(11), Integer.valueOf(3));

        assertEquals(
                expected,
                ShellFullscreenTaskPlanes.surfaceLayers(
                        new int[]{10, 20, 11},
                        planeIds(10, 11),
                        false));
    }

    @Test
    public void keepsPlaneSurfacesOrderedBelowDesktopWorkspace() {
        final Map<Integer, Integer> expected = new LinkedHashMap<>();
        expected.put(Integer.valueOf(10), Integer.valueOf(-2));
        expected.put(Integer.valueOf(11), Integer.valueOf(-1));

        assertEquals(
                expected,
                ShellFullscreenTaskPlanes.surfaceLayers(
                        new int[]{10, 11},
                        planeIds(10, 11),
                        true));
    }

    @Test
    public void lowersPlanesWithoutReversingTheirMixedStackOrder() {
        assertArrayEquals(
                new int[]{11, 10},
                ShellFullscreenTaskPlanes.planeBottomReorderOrder(
                        new int[]{10, 11, 20},
                        planeIds(10, 11)));
    }

    @Test
    public void ignoresOrdinaryTasksWhenLoweringFullscreenPlanes() {
        assertArrayEquals(
                new int[]{12, 11, 10},
                ShellFullscreenTaskPlanes.planeBottomReorderOrder(
                        new int[]{10, 20, 11, 21, 12, 22},
                        planeIds(10, 11, 12)));
    }

    @Test
    public void lowersOnlyCoveredPlanesWhenSelectingFullscreenPeer() {
        assertArrayEquals(
                new int[]{11, 10},
                ShellFullscreenTaskPlanes.coveredPlaneBottomReorderOrder(
                        new int[]{10, 11, 99, 12},
                        planeIds(10, 11, 12),
                        12));
    }

    @Test
    public void selectsFullscreenChildWhenFocusCrossesWorkspaceBoundary() {
        assertEquals(
                true,
                ShellFullscreenTaskPlanes.crossesFullscreenPlaneBoundary(
                        new int[]{20, 99, 10, 11},
                        planeIds(10, 11)));
    }

    @Test
    public void leavesFullscreenPlaneSwitchChildLifecycleUntouched() {
        assertEquals(
                false,
                ShellFullscreenTaskPlanes.crossesFullscreenPlaneBoundary(
                        new int[]{10, 11},
                        planeIds(10, 11)));
    }

    @Test
    public void activatingCoveredFreeformDoesNotRaiseItsCoveredPeer() {
        // Firefox covers both Files and Golly even when all three report visible.
        final ShellFullscreenTaskPlanes.ForegroundWorkspace foreground =
                ShellFullscreenTaskPlanes.foregroundWorkspace(Arrays.asList(
                        task(10, 1), task(21, 5), task(20, 5), task(99, 1)), 99);
        assertEquals(10, foreground.fullscreenTaskId);
        assertEquals(Collections.emptyList(), foreground.freeformTaskIds);
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        20, 99, new int[]{20}, planeIds(10),
                        foreground.freeformTaskIds, foreground.fullscreenTaskId, true);
        assertArrayEquals(new int[]{20}, order.freeformTaskIds);
        assertEquals(10, order.fullscreenTaskId);
    }

    @Test
    public void captionlessWindowKeepsItsPlaceAmongExposedWindows() {
        // A maximized window without Android's caption is a multi-window root: still a window.
        final ShellFullscreenTaskPlanes.ForegroundWorkspace foreground =
                ShellFullscreenTaskPlanes.foregroundWorkspace(Arrays.asList(
                        task(22, 6), task(21, 5), task(10, 1), task(99, 1)), 99);
        assertEquals(10, foreground.fullscreenTaskId);
        assertEquals(Arrays.asList(21, 22), foreground.freeformTaskIds);
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        22, 99, new int[]{22}, planeIds(10),
                        foreground.freeformTaskIds, foreground.fullscreenTaskId, true);
        assertArrayEquals(new int[]{21, 22}, order.freeformTaskIds);
        assertEquals(10, order.fullscreenTaskId);
    }

    @Test
    public void activationKeepsExposedPeersWithoutRestoringCoveredPeers() {
        final ShellFullscreenTaskPlanes.ForegroundWorkspace foreground =
                ShellFullscreenTaskPlanes.foregroundWorkspace(Arrays.asList(
                        task(23, 5), task(22, 5), task(10, 1), task(21, 5),
                        task(20, 5), task(99, 1)), 99);
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        20, 99, new int[]{20}, planeIds(10),
                        foreground.freeformTaskIds, foreground.fullscreenTaskId, true);
        assertArrayEquals(new int[]{22, 23, 20}, order.freeformTaskIds);
    }

    @Test
    public void activationFromHomeDoesNotResurrectFullscreenBackground() {
        final ShellFullscreenTaskPlanes.ForegroundWorkspace foreground =
                ShellFullscreenTaskPlanes.foregroundWorkspace(Arrays.asList(
                        task(99, 1), task(10, 1), task(21, 5), task(20, 5)), 99);
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        20, 99, new int[]{20}, planeIds(10),
                        foreground.freeformTaskIds, foreground.fullscreenTaskId, true);
        assertNotNull(order);
        assertEquals(-1, order.fullscreenTaskId);
        assertArrayEquals(new int[]{20}, order.freeformTaskIds);
    }

    @Test
    public void explicitRestoreCanRecoverCoveredPeersAndFullscreenBackground() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        20, 99, new int[]{10, 21, 20}, planeIds(10),
                        Collections.emptyList(), -1, true);
        assertArrayEquals(new int[]{21, 20}, order.freeformTaskIds);
        assertEquals(10, order.fullscreenTaskId);
    }

    @Test
    public void explicitRestoreOrdersItsFullscreenBackgroundInHierarchyAndSurfaces() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        20, 99, new int[]{10, 21, 20}, planeIds(10, 11),
                        Collections.emptyList(), -1, true);
        assertArrayEquals(new int[]{11, 10, 21, 20},
                ShellFullscreenTaskPlanes.mixedSurfaceOrder(
                        new int[]{10, 11, 21, 20}, order));
    }

    @Test
    public void presentWorkspaceKeepsFullscreenBelowHome() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        20, 99, new int[]{10, 99, 21, 20}, planeIds(10),
                        Arrays.asList(22), 10, true);
        assertEquals(-1, order.fullscreenTaskId);
        assertArrayEquals(new int[]{21, 20}, order.freeformTaskIds);
    }

    @Test
    public void demotionDoesNotReintroduceTheConcealedWindow() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        21, 99, new int[]{20, 99, 10, 21}, planeIds(10),
                        Arrays.asList(21, 20), 10, true);
        assertArrayEquals(new int[]{21}, order.freeformTaskIds);
        assertEquals(10, order.fullscreenTaskId);
    }

    @Test
    public void raisesWorkspaceForSelectedFreeformTask() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        20,
                        99,
                        new int[]{20},
                        planeIds(10, 11),
                        Arrays.asList(20),
                        11,
                        true);
        assertNotNull(order);
        assertEquals(20, order.targetTaskId);
        assertEquals(99, order.desktopHostTaskId);
        assertEquals(11, order.fullscreenTaskId);
        assertArrayEquals(new int[]{20}, order.freeformTaskIds);
        assertEquals(false, order.fullscreenForeground);
    }

    @Test
    public void raisesSelectedFullscreenAboveVisibleFreeformWorkspace() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        11,
                        99,
                        new int[]{10, 11},
                        planeIds(10, 11),
                        Arrays.asList(20),
                        10,
                        false);
        assertNotNull(order);
        assertEquals(11, order.targetTaskId);
        assertEquals(11, order.fullscreenTaskId);
        assertArrayEquals(new int[]{20}, order.freeformTaskIds);
        assertEquals(true, order.fullscreenForeground);
    }

    @Test
    public void lowersDemotedFreeformWorkspaceBelowFullscreenPeer() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                11,
                99,
                new int[]{20, 99, 11},
                planeIds(10, 11),
                Arrays.asList(20),
                10,
                false);
        assertNotNull(order);
        assertArrayEquals(new int[]{20}, order.freeformTaskIds);
        assertEquals(true, order.fullscreenForeground);
    }

    @Test
    public void movesExplicitFreeformBlockersBelowFullscreenPeer() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        11,
                        99,
                        new int[]{20, 99, 21, 11},
                        planeIds(10, 11),
                        Arrays.asList(20, 21),
                        10,
                        false);
        assertNotNull(order);
        assertArrayEquals(new int[]{20, 21}, order.freeformTaskIds);
        assertEquals(true, order.fullscreenForeground);
    }

    @Test
    public void demotionRetainsCoveredBlockerBeforeActivatingAnotherFreeform() {
        // Demoting Golly must lower its root, not only raise Firefox's plane.
        // Files is selected next and must not expose that old Golly surface.
        final ShellFullscreenTaskPlanes.MixedStackOrder demotion =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        10, 99, new int[]{20, 99, 10}, planeIds(10),
                        Collections.emptyList(), 10, false);
        assertNotNull(demotion);
        assertArrayEquals(new int[]{20}, demotion.freeformTaskIds);
        assertEquals(true, demotion.fullscreenForeground);

        final ShellFullscreenTaskPlanes.ForegroundWorkspace foreground =
                ShellFullscreenTaskPlanes.foregroundWorkspace(Arrays.asList(
                        task(10, 1), task(99, 1), task(20, 5), task(21, 5)), 99);
        final ShellFullscreenTaskPlanes.MixedStackOrder activation =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        21, 99, new int[]{21}, planeIds(10),
                        foreground.freeformTaskIds, foreground.fullscreenTaskId, true);
        assertArrayEquals(new int[]{21}, activation.freeformTaskIds);
        assertEquals(10, activation.fullscreenTaskId);
    }

    @Test
    public void movesOmittedVisibleFreeformBlockerBelowFullscreenPeer() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        11,
                        99,
                        new int[]{10, 99, 11},
                        planeIds(10, 11),
                        Arrays.asList(20),
                        10,
                        false);
        assertNotNull(order);
        assertArrayEquals(new int[]{20}, order.freeformTaskIds);
        assertEquals(true, order.fullscreenForeground);
    }

    @Test
    public void layersFreeformWorkspaceBelowSelectedFullscreenPlane() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        11,
                        99,
                        new int[]{11},
                        planeIds(10, 11),
                        Arrays.asList(20),
                        10,
                        false);

        assertArrayEquals(
                new int[]{10, 20, 11},
                ShellFullscreenTaskPlanes.mixedSurfaceOrder(
                        new int[]{10, 11}, order));
    }

    @Test
    public void layersSelectedFreeformWorkspaceAboveFullscreenPlanes() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        20,
                        99,
                        new int[]{20},
                        planeIds(10, 11),
                        Arrays.asList(20),
                        11,
                        true);

        assertArrayEquals(
                new int[]{10, 11, 20},
                ShellFullscreenTaskPlanes.mixedSurfaceOrder(
                        new int[]{10, 11, 20}, order));
        assertEquals(true, order.selectsFreeformTask(20));
        assertEquals(false, order.selectsFreeformTask(19));
    }

    @Test
    public void fullscreenMixedOrderDoesNotSelectAFreeformParent() {
        final ShellFullscreenTaskPlanes.MixedStackOrder order =
                ShellFullscreenTaskPlanes.buildMixedStackOrder(
                        11,
                        99,
                        new int[]{20, 11},
                        planeIds(10, 11),
                        Arrays.asList(20),
                        10,
                        false);

        assertEquals(false, order.selectsFreeformTask(20));
    }

    private static FrameworkTaskSnapshot task(final int taskId, final int mode) {
        return new FrameworkTaskSnapshot(null, taskId, taskId, 4, 1, mode,
                FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD,
                null, null, "", "", "", "", -1, "", null, true, false, null);
    }

    private static java.util.List<Integer> asList(final int[] values) {
        final java.util.List<Integer> result = new java.util.ArrayList<>();
        for (final int value : values) {
            result.add(Integer.valueOf(value));
        }
        return result;
    }

    private static Set<Integer> planeIds(final Integer... values) {
        return new LinkedHashSet<>(Arrays.asList(values));
    }
}
