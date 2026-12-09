package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

public final class DesktopTaskControllerTest {
    @Test
    public void desktopWorkspaceRetainsOnlyShellOwnedTasks() {
        final TaskRepository.TaskEntry host = task(
                40,
                BuildConfig.APPLICATION_ID + "/.DesktopActivity",
                "fullscreen", true, true);
        final TaskRepository.TaskEntry desktopWindow = task(
                41, "org.example.desktop/.MainActivity",
                "freeform", true, false);
        final TaskRepository.TaskEntry phoneDiagnostics = task(
                42,
                BuildConfig.APPLICATION_ID + "/.DiagnosticsActivity",
                "fullscreen", false, false);

        assertEquals(
                Arrays.asList(host, desktopWindow),
                DesktopTaskController.retainOwnedTasks(
                        Arrays.asList(
                                host, desktopWindow, phoneDiagnostics),
                        new HashSet<>(Arrays.asList(40, 41))));
    }

    @Test
    public void desktopSnapshotExcludesForeignPhoneTasks() {
        final TaskRepository.TaskEntry host = task(
                40,
                BuildConfig.APPLICATION_ID + "/.DesktopActivity",
                "fullscreen", true, true);
        final TaskRepository.TaskEntry desktopWindow = task(
                41, "org.example.desktop/.MainActivity",
                "freeform", true, false);
        final TaskRepository.TaskEntry phoneWindow = task(
                42, "org.example.phone/.MainActivity",
                "fullscreen", false, false);

        final TaskRepository.Snapshot selected =
                DesktopTaskController.retainOwnedSnapshot(
                        new TaskRepository.Snapshot(
                                Arrays.asList(
                                        phoneWindow,
                                        desktopWindow,
                                        host),
                                true,
                                ""),
                        true,
                        new HashSet<>(Arrays.asList(40, 41)));

        assertTrue(selected.available);
        assertEquals(
                Arrays.asList(desktopWindow, host),
                selected.tasks);
    }

    @Test
    public void desktopSnapshotFailsClosedUntilOwnershipIsReady() {
        final TaskRepository.TaskEntry phoneWindow = task(
                42, "org.example.phone/.MainActivity",
                "fullscreen", true, true);

        final TaskRepository.Snapshot selected =
                DesktopTaskController.retainOwnedSnapshot(
                        new TaskRepository.Snapshot(
                                Collections.singletonList(phoneWindow),
                                true,
                                ""),
                        false,
                        Collections.emptySet());

        assertFalse(selected.available);
        assertTrue(selected.tasks.isEmpty());
        assertEquals("desktop task ownership unavailable", selected.error);
    }

    @Test
    public void identifiesBothDesktopHostActivities() {
        assertTrue(DesktopTaskController.isDesktopHostTask(task(
                "io.github.mekhontsev.magicdesk/.DesktopActivity")));
        assertTrue(DesktopTaskController.isDesktopHostTask(task(
                "io.github.mekhontsev.magicdesk/"
                        + "io.github.mekhontsev.magicdesk.DesktopActivity")));
        assertTrue(DesktopTaskController.isDesktopHostTask(task(
                "io.github.mekhontsev.magicdesk/.PhoneHomeActivity")));
        assertTrue(DesktopTaskController.isDesktopHostTask(task(
                "io.github.mekhontsev.magicdesk/"
                        + "io.github.mekhontsev.magicdesk."
                        + "PhoneHomeActivity")));
        assertFalse(DesktopTaskController.isDesktopHostTask(task(
                "io.github.mekhontsev.magicdesk/.DesktopSelfTestActivity")));
        assertFalse(DesktopTaskController.isDesktopHostTask(task(
                "io.github.mekhontsev.magicdesk/.DiagnosticsActivity")));
    }

    @Test
    public void prefersActiveTaskOverVisibleTopFallback() {
        final TaskRepository.TaskEntry visibleTop = task(
                10, "com.example.top/.MainActivity", true, false);
        final TaskRepository.TaskEntry active = task(
                11, "com.example.active/.MainActivity", true, true);

        assertEquals(active, DesktopTaskController.selectTopVisibleTask(
                Arrays.asList(visibleTop, active), DesktopWindowAction.FULLSCREEN));
    }

    @Test
    public void fallsBackToTopVisibleTaskWhenActiveFlagIsStale() {
        final TaskRepository.TaskEntry visibleTop = task(
                10, "com.example.top/.MainActivity", true, false);
        final TaskRepository.TaskEntry visibleBehind = task(
                11, "com.example.behind/.MainActivity", true, false);

        assertEquals(visibleTop, DesktopTaskController.selectTopVisibleTask(
                Arrays.asList(visibleTop, visibleBehind), DesktopWindowAction.FULLSCREEN));
    }

    @Test
    public void shortcutKeepsKnownFocusedTaskAcrossSyntheticActiveSnapshots() {
        final TaskRepository.TaskEntry syntheticActive = task(
                10, "com.example.previous/.MainActivity", true, true);
        final TaskRepository.TaskEntry knownFocused = task(
                11, "com.example.console/.MainActivity", true, false);

        assertEquals(knownFocused,
                DesktopTaskController.selectShortcutTask(
                        Arrays.asList(syntheticActive, knownFocused), 11, DesktopWindowAction.RESTORE));
    }

    @Test
    public void shortcutDoesNotRetargetFromHiddenFocusedTask() {
        final TaskRepository.TaskEntry visible = task(
                10, "com.example.visible/.MainActivity", true, true);
        final TaskRepository.TaskEntry hidden = task(
                11, "com.example.hidden/.MainActivity", false, false);

        assertNull(DesktopTaskController.selectShortcutTask(
                Arrays.asList(visible, hidden), 11, DesktopWindowAction.RESTORE));
    }

    @Test
    public void shortcutKeepsExplicitlyFocusedTaskAcrossStaleSnapshot() {
        final TaskRepository.TaskEntry staleActive = task(
                10, "com.example.previous/.MainActivity", true, true);
        final TaskRepository.TaskEntry focused = task(
                11, "com.example.focused/.MainActivity", true, false);

        assertEquals(focused, DesktopTaskController.selectShortcutTask(
                Arrays.asList(staleActive, focused), 11, DesktopWindowAction.FULLSCREEN));
    }

    @Test
    public void shortcutDoesNotRetargetWhenFocusedTaskDisappeared() {
        final TaskRepository.TaskEntry active = task(
                10, "com.example.active/.MainActivity", true, true);

        assertNull(DesktopTaskController.selectShortcutTask(
                Arrays.asList(active), 11, DesktopWindowAction.FULLSCREEN));
    }

    @Test
    public void shortcutFallsBackOnlyBeforeFocusIsObserved() {
        final TaskRepository.TaskEntry active = task(
                10, "com.example.active/.MainActivity", true, true);

        assertEquals(active, DesktopTaskController.selectShortcutTask(
                Collections.singletonList(active), -1, DesktopWindowAction.FULLSCREEN));
    }

    @Test
    public void launchedTaskRemainsShortcutTargetAfterDelayedHiddenSnapshot() {
        final TaskRepository.TaskEntry previous = task(
                10, "com.example.previous/.MainActivity", true, true);
        final TaskRepository.TaskEntry beforeLaunch = task(
                11, "net.sf.golly/.MainActivity", false, false);
        final TaskRepository.TaskEntry afterLaunch = task(
                11, "net.sf.golly/.MainActivity", true, true);

        assertNull(DesktopTaskController.selectShortcutTask(
                Arrays.asList(previous, beforeLaunch), 11, DesktopWindowAction.RESTORE));
        assertEquals(afterLaunch, DesktopTaskController.selectShortcutTask(
                Arrays.asList(afterLaunch, previous), 11, DesktopWindowAction.RESTORE));
    }

    @Test
    public void cachedShortcutDoesNotGuessWhenFocusedTaskIsMissing() {
        final TaskRepository.TaskEntry staleVisible = task(
                10, "com.example.previous/.MainActivity", true, true);

        assertNull(DesktopTaskController.findKnownShortcutTask(
                Arrays.asList(staleVisible), 11, DesktopWindowAction.FULLSCREEN));
    }

    @Test
    public void windowCommandsCannotTreatAnArbitraryModeAsFullscreen() {
        final TaskRepository.TaskEntry fullscreen = task(
                11, "com.example.foreground/.MainActivity", "fullscreen", true, false);
        // Typed snapshots serialize pinned, multi-window and undefined modes numerically.
        for (String mode : Arrays.asList("2", "6", "0", "unknown")) {
            final TaskRepository.TaskEntry other = task(
                    10, "com.example.video/.MainActivity", mode, true, true);
            final java.util.List<TaskRepository.TaskEntry> tasks = Arrays.asList(other, fullscreen);
            assertNull(mode, DesktopTaskController.selectShortcutTask(tasks, other.taskId, DesktopWindowAction.RESTORE));
            assertEquals(mode, fullscreen, DesktopTaskController.selectShortcutTask(tasks, -1, DesktopWindowAction.RESTORE));
            assertNull(mode, DesktopTaskController.selectShortcutTask(
                    Collections.singletonList(other), -1, DesktopWindowAction.RESTORE));
        }
    }

    @Test
    public void boundedShortcutRejectsFullscreenFocusedTask() {
        final TaskRepository.TaskEntry fallback = task(
                10, "com.example.window/.MainActivity", true, false);
        final TaskRepository.TaskEntry fullscreen = task(
                11,
                "com.example.fullscreen/.MainActivity",
                "fullscreen",
                true,
                true);

        assertNull(DesktopTaskController.selectShortcutTask(
                Arrays.asList(fallback, fullscreen), 11, DesktopWindowAction.FULLSCREEN));
    }

    @Test
    public void closeSelectsNextVisibleTaskBeforeDesktopHost() {
        final TaskRepository.TaskEntry closing = task(
                10, "com.example.top/.MainActivity", true, true);
        final TaskRepository.TaskEntry survivor = task(
                11, "com.example.behind/.MainActivity", true, false);

        assertEquals(11, DesktopTaskController.selectCloseSurvivorTaskId(
                Arrays.asList(closing, survivor), 10, 99));
    }

    @Test
    public void closeFallsBackToDesktopHostWithoutAnotherVisibleTask() {
        assertEquals(99, DesktopTaskController.selectCloseSurvivorTaskId(
                null, 10, 99));
        assertEquals(99, DesktopTaskController.selectCloseSurvivorTaskId(
                Arrays.asList(task(
                        10,
                        "com.example.top/.MainActivity",
                        true,
                        true)),
                10,
                99));
    }

    @Test
    public void showDesktopBuildsOneHomeTargetedWorkspaceCommand() {
        final TaskRepository.TaskEntry top = task(
                10, "com.example.top/.MainActivity", true, true);
        final TaskRepository.TaskEntry bottom = task(
                11, "com.example.bottom/.MainActivity", true, false);
        final TaskRepository.TaskEntry host = task(
                "io.github.mekhontsev.magicdesk/.DesktopActivity");
        final TaskbarTaskOrder.DesktopPresentation presentation =
                TaskbarTaskOrder.presentDesktop(
                        new TaskRepository.Snapshot(
                                Arrays.asList(top, bottom, host),
                                true,
                                ""),
                        Collections.emptyList(),
                        Collections.emptySet(),
                        host.taskId);

        assertEquals(Arrays.asList(11, 10, 1),
                presentation.physicalOrder);
        assertEquals(Arrays.asList(11, 10), presentation.restoreOrder);
        assertEquals(2, presentation.newlyConcealedTaskIds.size());
        assertTrue(presentation.newlyConcealedTaskIds.contains(
                Integer.valueOf(10)));
        assertTrue(presentation.newlyConcealedTaskIds.contains(
                Integer.valueOf(11)));
    }

    @Test
    public void showDesktopKeepsPreviouslyConcealedTasksOutOfRestorePlan() {
        final TaskRepository.TaskEntry top = task(
                10, "com.example.top/.MainActivity", true, true);
        final TaskRepository.TaskEntry bottom = task(
                11, "com.example.bottom/.MainActivity", true, false);
        final TaskRepository.TaskEntry host = task(
                "io.github.mekhontsev.magicdesk/.DesktopActivity");

        final TaskbarTaskOrder.DesktopPresentation presentation =
                TaskbarTaskOrder.presentDesktop(
                        new TaskRepository.Snapshot(
                                Arrays.asList(top, bottom, host),
                                true,
                                ""),
                        Collections.emptyList(),
                        Collections.singleton(Integer.valueOf(10)),
                        host.taskId);

        assertEquals(Arrays.asList(11, 1), presentation.physicalOrder);
        assertEquals(Collections.singletonList(Integer.valueOf(11)),
                presentation.restoreOrder);
        assertEquals(Collections.singleton(Integer.valueOf(11)),
                presentation.newlyConcealedTaskIds);
    }

    @Test
    public void presentWorkspaceDemotesFullscreenAndRaisesEveryFreeform() {
        final TaskRepository.TaskEntry fullscreen = task(
                12, "com.example.fullscreen/.MainActivity",
                "fullscreen", true, true);
        final TaskRepository.TaskEntry top = task(
                10, "com.example.top/.MainActivity", true, false);
        final TaskRepository.TaskEntry lower = task(
                11, "com.example.lower/.MainActivity", false, false);
        final TaskRepository.TaskEntry host = task(
                "io.github.mekhontsev.magicdesk/.DesktopActivity");

        final TaskbarTaskOrder.WorkspacePresentation presentation =
                TaskbarTaskOrder.presentWorkspace(
                        new TaskRepository.Snapshot(
                                Arrays.asList(
                                        fullscreen, top, host, lower),
                                true,
                                ""),
                        Arrays.asList(top, lower),
                        host.taskId);

        assertEquals(Arrays.asList(12, 1, 11, 10),
                presentation.physicalOrder);
        assertEquals(new HashSet<>(Arrays.asList(10, 11)),
                presentation.freeformTaskIds);
        assertEquals(Collections.singleton(Integer.valueOf(12)),
                presentation.fullscreenTaskIds);
    }

    @Test
    public void presentWorkspaceTargetsHostWithoutFreeformWindows() {
        final TaskRepository.TaskEntry fullscreen = task(
                12, "com.example.fullscreen/.MainActivity",
                "fullscreen", true, true);
        final TaskRepository.TaskEntry host = task(
                "io.github.mekhontsev.magicdesk/.DesktopActivity");

        final TaskbarTaskOrder.WorkspacePresentation presentation =
                TaskbarTaskOrder.presentWorkspace(
                        new TaskRepository.Snapshot(
                                Arrays.asList(fullscreen, host),
                                true,
                                ""),
                        Collections.emptyList(),
                        host.taskId);

        assertEquals(Arrays.asList(12, 1), presentation.physicalOrder);
        assertTrue(presentation.freeformTaskIds.isEmpty());
        assertEquals(Collections.singleton(Integer.valueOf(12)),
                presentation.fullscreenTaskIds);
    }

    @Test
    public void showDesktopRestoreDropsClosedTasksWithoutReordering() {
        final TaskRepository.TaskEntry bottom = task(
                12, "com.example.bottom/.MainActivity", true, false);
        final TaskRepository.TaskEntry top = task(
                10, "com.example.top/.MainActivity", true, true);

        assertEquals(
                Arrays.asList(12, 10),
                DesktopTaskController.liveTaskOrder(
                        Arrays.asList(top, bottom),
                        2,
                        Arrays.asList(12, 11, 10)));
    }

    private static TaskRepository.TaskEntry task(final String componentName) {
        return new TaskRepository.TaskEntry(
                1,
                1,
                2,
                "io.github.mekhontsev.magicdesk",
                componentName,
                componentName,
                "fullscreen",
                new Rect(0, 0, 100, 100),
                false,
                true,
                true);
    }

    @Test
    public void framesAVisibleFreeformWindowOfTheDefaultTaskAreaWhereItIs() {
        assertTrue(DesktopTaskController.isUnframedWindow(window(41, "freeform", true, 1), 2));
        // A task whose area Android does not report is judged by its presentation alone.
        assertTrue(DesktopTaskController.isUnframedWindow(window(41, "freeform", true, -1), 2));
    }

    /** Android took the task out of fullscreen; its plane lets it go into its frame. */
    @Test
    public void leavesATaskStillInAFullscreenPlaneToItsPlane() {
        assertFalse(DesktopTaskController.isUnframedWindow(
                window(41, "freeform", true, 20221), 2));
    }

    @Test
    public void framesNoHiddenFullscreenFramedOrOtherDisplayWindow() {
        assertFalse(DesktopTaskController.isUnframedWindow(window(41, "freeform", false, 1), 2));
        assertFalse(DesktopTaskController.isUnframedWindow(window(41, "fullscreen", true, 1), 2));
        assertFalse(DesktopTaskController.isUnframedWindow(window(41, "freeform", true, 1), 3));
        assertFalse(DesktopTaskController.isUnframedWindow(
                window(41, "multi-window", true, 1).framedBy(
                        window(42, "multi-window", false, 1)), 2));
    }

    private static TaskRepository.TaskEntry window(final int taskId, final String windowingMode,
            final boolean visible, final int areaId) {
        final TaskRepository.TaskEntry task = new TaskRepository.TaskEntry(taskId, taskId, 2,
                "org.example", "org.example/.Main", "org.example/.Main", windowingMode,
                new Rect(0, 0, 100, 100), FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD, 240,
                false, visible, false, 0, areaId);
        // Android's local JVM stub does not copy Rect constructor fields.
        task.bounds.right = 100;
        task.bounds.bottom = 100;
        return task;
    }

    private static TaskRepository.TaskEntry task(
            final int taskId,
            final String componentName,
            final boolean visible,
            final boolean active) {
        return task(taskId, componentName, "freeform", visible, active);
    }

    private static TaskRepository.TaskEntry task(
            final int taskId,
            final String componentName,
            final String windowingMode,
            final boolean visible,
            final boolean active) {
        final String packageName = componentName.substring(
                0, componentName.indexOf('/'));
        final TaskRepository.TaskEntry task = new TaskRepository.TaskEntry(
                taskId,
                taskId,
                2,
                packageName,
                componentName,
                componentName,
                windowingMode,
                new Rect(0, 0, 100, 100),
                false,
                visible,
                active);
        // Android's local JVM stub does not copy Rect constructor fields.
        task.bounds.right = 100;
        task.bounds.bottom = 100;
        return task;
    }
}
