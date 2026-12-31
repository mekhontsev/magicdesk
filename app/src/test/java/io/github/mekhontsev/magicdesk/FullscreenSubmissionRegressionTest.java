package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class FullscreenSubmissionRegressionTest {
    @Test
    public void directLaunchAccountsForTheSameExposedRootsAsSelection() throws Exception {
        String owner = "ShellFullscreenTaskPlanes";
        RuntimeSourceFixture.verify("""
                static final int WINDOWING_MODE_FULLSCREEN = 1, WINDOWING_MODE_FREEFORM = 5;
                static class DesktopTaskDensity { static final int UNCHANGED = -1; }
                static class ShellFullscreenTaskArea {
                    interface FullscreenTaskStarter { int start(Object token); }
                    enum FocusResult { NOT_HANDLED, DESKTOP_FOREGROUND, FULLSCREEN_FOREGROUND, WORKSPACE_FOREGROUND }
                }
                static class TaskDisplayAreaHandle {
                    Object token() { return this; }
                    int featureId() { return 100; }
                }
                static class ShellDesktopTaskOwnership {
                    int desktopHostTaskId() { return 99; }
                    boolean isDesktopHostTask(int id) { return id == 99; }
                    boolean isDesktopTask(Object t) { return true; }
                }
                static class FrameworkTaskSnapshot {
                    final int taskId, windowingMode;
                    final Object task = this;
                    boolean visible = true;
                    FrameworkTaskSnapshot(int id, int mode) { taskId = id; windowingMode = mode; }
                }
                static final FrameworkTaskSnapshot target = new FrameworkTaskSnapshot(42,1);
                static final FrameworkTaskSnapshot home = new FrameworkTaskSnapshot(99,1);
                static final FrameworkTaskSnapshot peer = new FrameworkTaskSnapshot(21,5);
                static List<FrameworkTaskSnapshot> roots;
                static class HiddenTaskApi {
                    record DisplayTasks(Object service, int display) {
                        Object require(int id) {
                            return roots.stream().filter(t -> t.taskId == id).findFirst().orElseThrow();
                        }
                        List<?> all() { return roots; }
                    }
                    static int getTaskId(Object task) { return ((FrameworkTaskSnapshot)task).taskId; }
                    static int getTaskWindowingMode(Object task) { return ((FrameworkTaskSnapshot)task).windowingMode; }
                }
                static class FrameworkTaskSnapshotSource {
                    static List<FrameworkTaskSnapshot> readWindowState(Object service, int display, List<?> sample) {
                        check(sample == roots && roots.contains(peer), "redundant hierarchy query");
                        return roots;
                    }
                }
                int mDisplayId = 7, selections;
                Object mService;
                final Map<Integer,TaskDisplayAreaHandle> mPlanes = new HashMap<>();
                final List<Integer> mPlaneOrder = new ArrayList<>();
                boolean planesBelowWorkspace() { return false; }
                void discardStalePlaneRecords(Object service, int display) {}
                void discardStalePlaneRecords(Object service, List<?> sample) {
                    check(sample == roots, "residency and focus used different task samples");
                    if (!sample.contains(target)) {
                        mPlanes.remove(42);
                        mPlaneOrder.remove(Integer.valueOf(42));
                    }
                }
                TaskDisplayAreaHandle acquirePlane(Object service, int display) { return new TaskDisplayAreaHandle(); }
                void applyPlaneDensity(Object service, TaskDisplayAreaHandle plane, int dpi) {}
                void waitForTaskInsidePlane(Object service, int display, int task, int area) {}
                void cleanupFailedLaunch(Object service, int display, int id, TaskDisplayAreaHandle plane) {}
                void focusDesktopHost(Object s, int d, int id, int[] ids, HiddenTaskApi.DisplayTasks tasks) {
                    throw new AssertionError("selected HOME");
                }
                int[] layers;
                void applyStableOrder(Object s, int d, List<Integer> fullscreen, int[] ids,
                        int entering, boolean force, int density, MixedStackOrder mixed) {
                    check(roots.contains(target), "selected a closed fullscreen background");
                    check(++selections == 1 && !force && ids[ids.length-1] == 42, "redundant selection");
                    int[] order = completeStableOrder(fullscreen, ids, mPlanes.keySet());
                    layers = mixedSurfaceOrder(order, mixed);
                }
                static void launch(List<FrameworkTaskSnapshot> stack, int... expected) throws Exception {
                    Fixture f = new Fixture();
                    roots = stack;
                    int id = f.launchFullscreen(f, 7, token -> 42, 320, new ShellDesktopTaskOwnership());
                    check(id == 42 && Arrays.equals(expected, f.layers), "wrong order " + Arrays.toString(f.layers));
                }
                public static void verify() throws Exception {
                    launch(List.of(peer, target, home), 21, 42);
                    launch(List.of(target, peer, home), 42);
                    launch(List.of(target, home), 42);
                    // The client has closed but its removal callback is still queued.
                    Fixture f = new Fixture();
                    roots = List.of(peer, home);
                    f.mPlanes.put(42, new TaskDisplayAreaHandle());
                    f.mPlaneOrder.add(42);
                    var result = f.focusStack(f, 7, new int[]{21}, new ShellDesktopTaskOwnership(),
                            new HiddenTaskApi.DisplayTasks(f, 7));
                    check(result == ShellFullscreenTaskArea.FocusResult.NOT_HANDLED && f.selections == 0,
                            "closed background remained in selection");
                }
                """ + RuntimeSourceFixture.nestedClass(owner, "MixedStackOrder")
                + RuntimeSourceFixture.nestedClass(owner, "ForegroundWorkspace")
                + RuntimeSourceFixture.nestedClass(owner, "WorkspaceModes")
                + RuntimeSourceFixture.methods(owner, "launchFullscreen", "focusStack", "mixedStackOrder",
                        "workspaceModes", "foregroundWorkspace", "composedFullscreenBackground",
                        "buildMixedStackOrder", "completeStableOrder", "mixedSurfaceOrder", "contains", "toIntArray"));
    }

    @Test
    public void laterAcquisitionFailureReleasesEarlierUnsubmittedReservation() throws Exception {
        verify("""
                f.failAcquisition = 2;
                try { f.apply(); throw new AssertionError("failure expected"); }
                catch (IllegalStateException expected) {}
                check(f.mAvailablePlanes.size() == 1, "earlier unsubmitted reservation was leaked");
                check(ShellWindowTransitionExecutor.submissions == 0, "acquisition failure submitted a transaction");
                """);
    }

    @Test
    public void postCommitSurfaceFailureRetainsOwnedSlots() throws Exception {
        verify("""
                f.failSurface = true;
                try { f.apply(); throw new AssertionError("failure expected"); }
                catch (IllegalStateException expected) {}
                check(ShellWindowTransitionExecutor.submissions == 1, "expected one owned submission");
                check(f.mAvailablePlanes.isEmpty(), "committed slot was returned to free pool");
                check(f.mPlanes.size() == 2, "committed residency ownership was lost");
                """);
    }

    @Test
    public void failedSubmissionRemainsReservedUntilObservationConfirmsIt() throws Exception {
        verify("""
                ShellWindowTransitionExecutor.fail = true;
                try { f.apply(); throw new AssertionError("failure expected"); }
                catch (IllegalStateException expected) {}
                check(ShellWindowTransitionExecutor.submissions == 1, "expected one owned submission");
                check(f.mAvailablePlanes.isEmpty(), "uncertain submission published free slots");
                check(f.mPlanes.size() == 2, "uncertain submission lost reservation identity");
                """);
    }

    private static void verify(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("""
                static class Rect {}
                static class TaskDisplayAreaHandle {
                    final int id; TaskDisplayAreaHandle(int id) { this.id = id; }
                    Object token() { return id; } int featureId() { return id; }
                }
                static class FrameworkWindowingApi {
                    Class<?> transactionClass() { return Object.class; }
                    Object newTransaction() { return new Object(); }
                    void setFocusable(Object transaction, Object token, boolean value) {}
                    void setWindowingMode(Object transaction, Object token, int value) {}
                    final Set<Object> reset = new HashSet<>();
                    void reparent(Object transaction, Object token, Object parent, boolean top) {
                        check(reset.remove(parent), "recovered parent carries stale density");
                    }
                    void setBounds(Object transaction, Object token, Rect bounds) {}
                    void reorder(Object transaction, Object token, boolean top, boolean parents) {}
                }
                static class FrameworkRuntime {
                    static FrameworkRuntime current() { return new FrameworkRuntime(); }
                    FrameworkWindowingApi windowing() { return new FrameworkWindowingApi(); }
                }
                static class HiddenTaskApi {
                    record DisplayTasks(Object service, int display) {
                        Object token(int id) { return id; }
                        Object require(int id) { return id; }
                    }
                    static int getTaskWindowingMode(Object task) { return 1; }
                }
                static class DesktopTaskDensity {
                    static final int UNCHANGED = -1;
                    static final int INHERIT = 0;
                    static void apply(FrameworkWindowingApi api, Object transaction, Object token, int density) {
                        if (density == INHERIT) api.reset.add(token);
                    }
                }
                static class TaskCaptionInsetsCommand { static void addCaptionInsetOperation(Object transaction, Object token, boolean excluded) {} }
                static class ShellWindowTransitionExecutor {
                    static int submissions; static boolean fail;
                    static void applyAtomic(Object service, Class<?> type, Object transaction) throws ReflectiveOperationException {
                        submissions++; if (fail) throw new IllegalStateException("submission failed");
                    }
                    static void applySelection(Object service, int display, Class<?> type, Object transaction, int mode) throws ReflectiveOperationException { applyAtomic(service, type, transaction); }
                }
                static class TaskDisplayAreaLaunchCommand {
                    static void moveExistingTaskAsFullscreen(Object service, int display, int task, Object token) {}
                    static void waitForTaskWindowingMode(Object service, int display, int task, int mode) {}
                }
                static class Log { static void i(String tag, String message) {} }
                static class MixedStackOrder { boolean fullscreenForeground; int fullscreenTaskId; }
                static final String TAG = "test";
                static final int WINDOWING_MODE_FULLSCREEN = 1;
                final Map<Integer, TaskDisplayAreaHandle> mPlanes = new LinkedHashMap<>();
                final List<TaskDisplayAreaHandle> mAvailablePlanes = new ArrayList<>();
                final List<Integer> mPlaneOrder = new ArrayList<>();
                final Set<TaskDisplayAreaHandle> mUnconfirmedPlanes = new LinkedHashSet<>();
                boolean mConcealedForShowDesktop, failSurface;
                int acquired, failAcquisition;
                TaskDisplayAreaHandle acquirePlane(Object service, int display) throws ReflectiveOperationException {
                    if (++acquired == failAcquisition) throw new IllegalStateException("acquisition failed");
                    return new TaskDisplayAreaHandle(acquired);
                }
                void waitForTaskInsidePlane(Object service, int display, int task, int feature) {}
                int[] completeStableOrder(List<Integer> known, int[] requested, Set<Integer> tasks) { return requested; }
                int[] mixedSurfaceOrder(int[] order, MixedStackOrder mixed) { return order; }
                boolean crossesFullscreenPlaneBoundary(int[] order, Set<Integer> tasks) { return false; }
                void addOrderOperations(HiddenTaskApi.DisplayTasks tasks, int[] order, FrameworkWindowingApi api, Object transaction, Map<Integer, TaskDisplayAreaHandle> planes, boolean crosses) {}
                void addMixedOrderOperations(HiddenTaskApi.DisplayTasks tasks, MixedStackOrder mixed, int[] order, FrameworkWindowingApi api, Object transaction, Map<Integer, TaskDisplayAreaHandle> planes) {}
                void setPlaneSurfacesVisible(boolean visible) {}
                void applySurfaceOrder(int[] order, Map<Integer, TaskDisplayAreaHandle> planes, boolean below) {
                    if (failSurface) throw new IllegalStateException("surface commit failed");
                }
                void apply() throws ReflectiveOperationException {
                    applyStableOrder(this, 4, List.of(41, 42), new int[]{41, 42}, -1, false, -1, null);
                }
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                """ + scenario + "}\n" + RuntimeSourceFixture.methods(
                "ShellFullscreenTaskPlanes", "applyStableOrder", "addPlaneFocusabilityOperations"));
    }
}
