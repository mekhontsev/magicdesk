package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.graphics.Rect;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public final class DesktopDisplayTaskStateTest {
    private static final int DISPLAY_ID = 71;

    private int mReleases;
    private final DesktopDisplayTaskState mState = new DesktopDisplayTaskState(() -> mReleases++);

    @Test
    public void copiedWorkspaceRetainsProfileAndPresentation() {
        final TaskRepository.TaskEntry task = new TaskRepository.TaskEntry(
                41, 42, DISPLAY_ID, "example.app", "example.app/.Main",
                "example.app/.Main", "freeform", new Rect(1, 2, 300, 400),
                1, 240, false, true, true, 10, 20001);
        mState.publish(Collections.singletonList(task), true);
        mState.beginFullscreenTransition(mState.visibleTasks(), -1);
        final TaskRepository.TaskEntry copy = mState.lastVisibleTasks().get(0);
        assertEquals(10, copy.userId);
        assertEquals(240, copy.densityDpi);
        assertEquals(task.activityType, copy.activityType);
        assertEquals(task.taskId, copy.taskId);
        assertEquals(task.rootTaskId, copy.rootTaskId);
        assertEquals(20001, copy.displayAreaFeatureId);
    }

    @Test
    public void successfulFullscreenTransitionPreservesPreviousWorkspace() {
        final TaskRepository.TaskEntry first = task(1);
        final TaskRepository.TaskEntry fullscreen = task(2);
        mState.publish(Arrays.asList(first, fullscreen), true);

        var entry = mState.beginFullscreenTransition(
                mState.visibleTasks(), fullscreen.taskId);
        mState.publish(Collections.singletonList(task(3)), true);
        entry.finish(true);

        assertTaskIds(mState.lastVisibleTasks(), 1);
    }

    @Test
    public void failedFullscreenTransitionUsesCurrentVisibleWorkspace() {
        final TaskRepository.TaskEntry fullscreen = task(2);
        mState.publish(Arrays.asList(task(1), fullscreen), true);

        var entry = mState.beginFullscreenTransition(
                mState.visibleTasks(), fullscreen.taskId);
        mState.publish(Collections.singletonList(task(3)), true);
        entry.finish(false);

        assertTaskIds(mState.lastVisibleTasks(), 3);
    }

    @Test
    public void completedTransitionAllowsWorkspaceUpdatesAgain() {
        mState.publish(Collections.singletonList(task(1)), true);
        mState.beginFullscreenTransition(mState.visibleTasks(), -1).finish(true);

        mState.publish(Collections.singletonList(task(4)), true);

        assertTaskIds(mState.lastVisibleTasks(), 4);
    }

    @Test
    public void completionOfFirstEntryCannotThawNewerWorkspace() {
        mState.publish(Arrays.asList(task(1), task(2), task(3)), true);
        var first = mState.beginFullscreenTransition(mState.visibleTasks(), 1);
        var second = mState.beginFullscreenTransition(mState.visibleTasks(), 2);
        first.finish(false);
        mState.publish(Collections.singletonList(task(4)), true);
        assertTaskIds(mState.lastVisibleTasks(), 1, 3);
        assertEquals(0, mReleases);
        first.finish(false);
        second.finish(true);
        assertEquals(1, mReleases);
        assertTaskIds(mState.lastVisibleTasks(), 1, 3);
    }

    @Test
    public void latestFailureUsesFinalVisibleStackOnlyAfterAllEntriesFinish() {
        mState.publish(Arrays.asList(task(1), task(2)), true);
        var first = mState.beginFullscreenTransition(mState.visibleTasks(), 1);
        var last = mState.beginFullscreenTransition(mState.visibleTasks(), 2);
        last.finish(false);
        mState.publish(Collections.singletonList(task(3)), true);
        assertTaskIds(mState.lastVisibleTasks(), 1);
        first.finish(true);
        assertTaskIds(mState.lastVisibleTasks(), 3);
        assertEquals(1, mReleases);
    }

    @Test
    public void oldSessionCannotReleaseNewSessionCapture() {
        var old = mState.beginFullscreenTransition(Collections.singletonList(task(1)), -1);
        mState.clear();
        var current = mState.beginFullscreenTransition(Collections.singletonList(task(2)), -1);
        old.finish(false);
        mState.publish(Collections.singletonList(task(3)), true);
        assertTaskIds(mState.lastVisibleTasks(), 2);
        assertEquals(0, mReleases);
        current.finish(true);
        assertEquals(1, mReleases);
    }

    @Test
    public void clearRemovesDisplayState() {
        mState.publish(Collections.singletonList(task(1)), true);

        mState.clear();

        assertNull(mState.visibleTasks());
        assertNull(mState.hasVisibleAppTask());
        assertEquals(Collections.emptyList(), mState.lastVisibleTasks());
    }

    private static void assertTaskIds(
            final List<TaskRepository.TaskEntry> tasks,
            final int... expectedTaskIds) {
        assertEquals(expectedTaskIds.length, tasks.size());
        for (int index = 0; index < expectedTaskIds.length; index++) {
            assertEquals(expectedTaskIds[index], tasks.get(index).taskId);
        }
    }

    private static TaskRepository.TaskEntry task(final int taskId) {
        return new TaskRepository.TaskEntry(
                taskId,
                taskId,
                DISPLAY_ID,
                "example.app" + taskId,
                "example.app" + taskId + "/.MainActivity",
                "example.app" + taskId + "/.MainActivity",
                "freeform",
                new Rect(20 * taskId, 20, 400, 500),
                false,
                true,
                taskId == 1);
    }
}
