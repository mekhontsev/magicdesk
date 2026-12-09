package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;

import org.junit.Test;

import java.util.Set;

public final class ShellTaskLauncherTest {
    private static final int DISPLAY_ID = 9;

    @Test
    public void androidShowsAMaximizedWindowCaptionlessAndOthersFreeform() {
        assertEquals(FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW,
                ShellTaskLauncher.androidWindow(null, new Rect(),
                        DesktopTaskDensity.UNCHANGED, true).windowingMode());
        assertEquals(FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM,
                ShellTaskLauncher.androidWindow(null, new Rect(),
                        DesktopTaskDensity.UNCHANGED, false).windowingMode());
    }

    @Test
    public void matchingStandardTaskSatisfiesLaunchContract() {
        assertTrue(ShellTaskLauncher.launchTopologyViolation(
                task(DISPLAY_ID, 5,
                        FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD),
                DISPLAY_ID,
                5).isEmpty());
    }

    @Test
    public void launchContractIncludesExpectedActivityIdentity() {
        final FrameworkTaskSnapshot task = task(
                DISPLAY_ID,
                FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM,
                FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD);
        assertTrue(ShellTaskLauncher.launchContractViolation(
                task,
                LaunchActivityIdentity.packageScoped(
                        0, "com.example.app", null),
                DISPLAY_ID,
                FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM).isEmpty());
        assertTrue(ShellTaskLauncher.launchContractViolation(
                task,
                LaunchActivityIdentity.packageScoped(
                        0, "com.example.other", null),
                DISPLAY_ID,
                FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM)
                .contains("identity"));
    }

    @Test
    public void launchContractRejectsWrongTopology() {
        assertTrue(ShellTaskLauncher.launchTopologyViolation(
                task(DISPLAY_ID + 1, 5, 1),
                DISPLAY_ID,
                5).contains("entered display"));
        assertTrue(ShellTaskLauncher.launchTopologyViolation(
                task(DISPLAY_ID, 5, 2),
                DISPLAY_ID,
                5).contains("activityType=2"));
        assertTrue(ShellTaskLauncher.launchTopologyViolation(
                task(DISPLAY_ID, 1, 1),
                DISPLAY_ID,
                5).contains("windowingMode=1"));
    }

    @Test
    public void rollbackRequiresFreshTaskCreationEvidence() {
        assertTrue(ShellTaskLauncher.shouldRollbackTask(
                31, Set.of(10, 20), Set.of(31)));
        assertFalse(ShellTaskLauncher.shouldRollbackTask(
                20, Set.of(10, 20), Set.of(20)));
        assertFalse(ShellTaskLauncher.shouldRollbackTask(
                31, Set.of(10, 20), Set.of(32)));
    }

    @Test
    public void unqualifiedCallbackCannotPublishOrRemoveATask() throws Exception {
        final String launcher = "ShellTaskLauncher";
        final String command = "TaskDisplayAreaLaunchCommand";
        RuntimeSourceFixture.verify("""
                record ComponentName(String name) {}
                record Rect(Object source) {}
                record FrameworkTaskSnapshot(int taskId, int displayId, int userId, int activityType,
                        ComponentName topComponent, ComponentName rootComponent) {
                    static final int ACTIVITY_TYPE_STANDARD = 1;
                }
                record LaunchActivityIdentity(ComponentName requestedComponent) {
                    boolean matches(ComponentName c) { return requestedComponent.equals(c); }
                    boolean matchesTask(FrameworkTaskSnapshot t) { return t.userId == 0 && matches(t.rootComponent); }
                }
                static class EventDrivenWaits {
                    enum Reason { TASK_CREATION }
                    static void await(Object lock, Reason reason, long timeout) throws InterruptedException {
                        throw new AssertionError("callback was already delivered");
                    }
                }
                static class ShellActivityLaunchScope { void requireAdmitted() {} }
                static class Ownership {
                    int owner = -1;
                    void markDesktop(int id) { owner = id; }
                    void forget(int id) { check(owner == id, "forgot unowned task"); owner = -1; }
                }
                final Ownership mOwnership = new Ownership();
                final Object mService = new Object();
                final Listener mListener = null;
                static class FrameworkTaskSnapshotSource {
                    static FrameworkTaskSnapshot current;
                    static FrameworkTaskSnapshot findTask(Object s, int display, int id) { return current; }
                }
                static class TaskControlCommand {
                    static int removed = -1;
                    static boolean removeTask(Object s, int id) throws ReflectiveOperationException {
                        removed = id; return true;
                    }
                }
                public static void verify() { new Fixture().exercise(); }
                void exercise() {
                    var component = new ComponentName("fixture");
                    var identity = new LaunchActivityIdentity(component);
                    for (int location : new int[]{9, 0}) {
                        TaskControlCommand.removed = -1;
                        var launch = new PendingLaunch(identity, 9, new Rect(null), 5);
                        launch.mScope = new ShellActivityLaunchScope();
                        launch.onBeforeLaunch(new TaskDisplayAreaLaunchCommand.TaskLaunchBaseline(Set.of(1), Set.of(1,2)));
                        launch.onTaskObserved(31, component, true);
                        check(launch.singleTaskHint() == 31 && mOwnership.owner < 0, "callback claimed task");
                        var error = new IllegalStateException("start failed");
                        rollbackFailedLaunch(launch, error);
                        check(TaskControlCommand.removed < 0, "callback authorized removal");
                        launch.onTaskObserved(32, component, true);
                        check(launch.singleTaskHint() < 0, "competing callbacks pinned one task");
                        var right = new FrameworkTaskSnapshot(32, 9, 0, 1, component, component);
                        check(!launch.acceptsTask(new FrameworkTaskSnapshot(31,9,11,1,component,component))
                                && !launch.acceptsTask(new FrameworkTaskSnapshot(31,0,0,1,component,component))
                                && !launch.acceptsTask(new FrameworkTaskSnapshot(31,9,0,2,component,component))
                                && !launch.acceptsTask(new FrameworkTaskSnapshot(40,9,0,1,component,component))
                                && launch.acceptsTask(right), "candidate scope not enforced");
                        launch.onTaskReady(right);
                        check(mOwnership.owner == 32, "confirmed task not published");
                        FrameworkTaskSnapshotSource.current = new FrameworkTaskSnapshot(32,location,0,1,component,component);
                        rollbackFailedLaunch(launch, error);
                        check(TaskControlCommand.removed == (location == 9 ? 32 : -1)
                                && mOwnership.owner < 0, "incorrect rollback");
                    }
                }
                """ + RuntimeSourceFixture.nestedClass(launcher, "Listener")
                + RuntimeSourceFixture.nestedClass(launcher, "PendingLaunch")
                + RuntimeSourceFixture.methods(launcher, "shouldRollbackTask", "rollbackFailedLaunch")
                + "static class TaskDisplayAreaLaunchCommand {"
                + RuntimeSourceFixture.nestedClass(command, "TaskIdSource")
                + RuntimeSourceFixture.nestedClass(command, "TaskLaunchBaseline")
                + RuntimeSourceFixture.methods(command, "isFreshTaskId") + "}");
    }

    private static FrameworkTaskSnapshot task(
            final int displayId,
            final int windowingMode,
            final int activityType) {
        final String packageName = "com.example.app";
        final String flattened = packageName + "/.MainActivity";
        return new FrameworkTaskSnapshot(
                new Object(),
                31,
                31,
                displayId,
                1,
                windowingMode,
                activityType,
                null,
                null,
                flattened,
                flattened,
                packageName,
                packageName,
                10000,
                packageName,
                new Rect(0, 0, 1000, 700),
                true,
                true,
                null, null, 0);
    }
}
