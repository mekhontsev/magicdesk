package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;

import java.util.List;
import java.util.Set;

import org.junit.Test;

public final class CaptionlessLaunchAdoptionTest {
    private static final int DISPLAY_ID = 0;
    private static final int DEFAULT_AREA =
            TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId();

    private final CaptionlessLaunchAdoption mAdoption = new CaptionlessLaunchAdoption();

    @Test
    public void adoptsAFullscreenTaskThatAppearsWhileACaptionlessWindowHasFocus() {
        final TaskRepository.TaskEntry window = task(10, "multi-window", DEFAULT_AREA, true);
        assertTrue(observe(Set.of(10), window).isEmpty());
        final TaskRepository.TaskEntry started = task(11, "fullscreen", DEFAULT_AREA, true);
        assertEquals(List.of(started),
                observe(Set.of(10), started, unfocused(window)));
        // The adopted task keeps focus as a captionless window, so what it starts follows too.
        final TaskRepository.TaskEntry chained = task(12, "fullscreen", DEFAULT_AREA, true);
        assertEquals(List.of(chained),
                observe(Set.of(10), chained, unfocused(started), unfocused(window)));
    }

    @Test
    public void tasksPresentInTheFirstSnapshotAreNeverAdopted() {
        assertTrue(observe(Set.of(10), task(10, "multi-window", DEFAULT_AREA, true),
                task(11, "fullscreen", DEFAULT_AREA, false)).isEmpty());
        assertTrue(observe(Set.of(10), task(10, "multi-window", DEFAULT_AREA, true),
                task(11, "fullscreen", DEFAULT_AREA, false)).isEmpty());
    }

    @Test
    public void aFreeformOrForeignFocusLeavesNewFullscreenTasksAlone() {
        // A freeform window's launches already open as windows; Android leaves the rest fullscreen.
        final TaskRepository.TaskEntry freeform = task(10, "freeform", DEFAULT_AREA, true);
        observe(Set.of(10), freeform);
        assertTrue(observe(Set.of(10), task(11, "fullscreen", DEFAULT_AREA, true),
                unfocused(freeform)).isEmpty());
        final CaptionlessLaunchAdoption foreign = new CaptionlessLaunchAdoption();
        // An unowned multi-window task, such as a bubble, is not a captionless window.
        foreign.observe(DISPLAY_ID, List.of(task(20, "multi-window", DEFAULT_AREA, true)),
                Set.of(), true, task -> true);
        assertTrue(foreign.observe(DISPLAY_ID, List.of(task(21, "fullscreen", DEFAULT_AREA, true),
                task(20, "multi-window", DEFAULT_AREA, false)), Set.of(), true, task -> true).isEmpty());
    }

    @Test
    public void onlyNewUnownedRootApplicationsInTheDefaultAreaAreAdopted() {
        final TaskRepository.TaskEntry window = task(10, "multi-window", DEFAULT_AREA, true);
        observe(Set.of(10), window);
        final TaskRepository.TaskEntry owned = task(11, "fullscreen", DEFAULT_AREA, false);
        final TaskRepository.TaskEntry plane = task(12, "fullscreen", 20001, false);
        final TaskRepository.TaskEntry nested = new TaskRepository.TaskEntry(99, 13, DISPLAY_ID,
                "example.app13", "example.app13/.Main", "example.app13/.Main", "fullscreen",
                new Rect(), FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD, 240,
                false, true, false, 0, DEFAULT_AREA);
        final TaskRepository.TaskEntry home = new TaskRepository.TaskEntry(14, 14, DISPLAY_ID,
                "example.home", "example.home/.Home", "example.home/.Home", "fullscreen",
                new Rect(), FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD, 240,
                true, true, false, 0, DEFAULT_AREA);
        final TaskRepository.TaskEntry freeform = task(15, "freeform", DEFAULT_AREA, false);
        final TaskRepository.TaskEntry elsewhere = new TaskRepository.TaskEntry(16, 16, 3,
                "example.app16", "example.app16/.Main", "example.app16/.Main", "fullscreen",
                new Rect(), FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD, 240,
                false, true, false, 0, DEFAULT_AREA);
        final TaskRepository.TaskEntry independent = task(17, "fullscreen", DEFAULT_AREA, false);
        final TaskRepository.TaskEntry adopted = task(18, "fullscreen", DEFAULT_AREA, false);
        assertEquals(List.of(adopted), tasks(mAdoption.observe(DISPLAY_ID,
                List.of(owned, plane, nested, home, freeform, elsewhere, independent, adopted, window),
                Set.of(10, 11), true, task -> task.taskId != 17)));
    }

    @Test
    public void aFramedWindowStartsWindowsAndIsTheirSource() {
        // A framed window is a MULTI_WINDOW child of its window root, so Android opens what it
        // starts fullscreen just as for a captionless window.
        final TaskRepository.TaskEntry frame = task(9, "multi-window", DEFAULT_AREA, false);
        final TaskRepository.TaskEntry window =
                task(10, "multi-window", DEFAULT_AREA, true).framedBy(frame);
        assertTrue(CaptionlessLaunchAdoption.startsTasksOutsideDesktop(window));
        assertTrue(observe(Set.of(10), window).isEmpty());
        final TaskRepository.TaskEntry started = task(11, "fullscreen", DEFAULT_AREA, true);
        final List<CaptionlessLaunchAdoption.Adoption> adopted = mAdoption.observe(DISPLAY_ID,
                List.of(started, unfocused(window)), Set.of(10), true, task -> true);
        assertEquals(1, adopted.size());
        assertEquals(started, adopted.get(0).task());
        assertEquals(10, adopted.get(0).source().taskId);
        assertTrue(adopted.get(0).source().isFramedWindow());
    }

    @Test
    public void theAdoptedTaskKeepsItsSourceUntilFocusMoves() {
        final TaskRepository.TaskEntry window = task(10, "multi-window", DEFAULT_AREA, true);
        observe(Set.of(10), window);
        final TaskRepository.TaskEntry started = task(11, "fullscreen", DEFAULT_AREA, true);
        assertEquals(10, mAdoption.observe(DISPLAY_ID, List.of(started, unfocused(window)),
                Set.of(10), true, task -> true).get(0).source().taskId);
        // The adopted window is focused but not yet a window of Desktop; its source stays.
        final TaskRepository.TaskEntry chained = task(12, "fullscreen", DEFAULT_AREA, true);
        assertEquals(10, mAdoption.observe(DISPLAY_ID, List.of(chained, unfocused(started),
                unfocused(window)), Set.of(10), true, task -> true).get(0).source().taskId);
        // Once a freeform window has focus, nothing it starts is attributed to the old source.
        final TaskRepository.TaskEntry freeform = task(13, "freeform", DEFAULT_AREA, true);
        assertTrue(observe(Set.of(10, 13), freeform, unfocused(chained), unfocused(started),
                unfocused(window)).isEmpty());
        assertTrue(observe(Set.of(10, 13), task(14, "fullscreen", DEFAULT_AREA, true),
                unfocused(freeform), unfocused(chained), unfocused(started),
                unfocused(window)).isEmpty());
    }

    @Test
    public void unavailableCaptionlessWindowsAdoptNothing() {
        final TaskRepository.TaskEntry window = task(10, "multi-window", DEFAULT_AREA, true);
        observe(Set.of(10), window);
        final TaskRepository.TaskEntry started = task(11, "fullscreen", DEFAULT_AREA, true);
        assertTrue(mAdoption.observe(DISPLAY_ID, List.of(started, unfocused(window)),
                Set.of(10), false, task -> true).isEmpty());
        // Focus must be observed on a captionless window again before anything is adopted.
        assertTrue(observe(Set.of(10), task(12, "fullscreen", DEFAULT_AREA, false), started,
                unfocused(window)).isEmpty());
    }

    @Test
    public void aSnapshotWithoutFocusKeepsTheObservedSource() {
        final TaskRepository.TaskEntry window = task(10, "multi-window", DEFAULT_AREA, true);
        observe(Set.of(10), window);
        observe(Set.of(10), unfocused(window));
        final TaskRepository.TaskEntry started = task(11, "fullscreen", DEFAULT_AREA, true);
        assertEquals(List.of(started), observe(Set.of(10), started, unfocused(window)));
    }

    @Test
    public void resetForgetsTheObservedSnapshot() {
        final TaskRepository.TaskEntry window = task(10, "multi-window", DEFAULT_AREA, true);
        observe(Set.of(10), window);
        mAdoption.reset();
        assertTrue(observe(Set.of(10), task(11, "fullscreen", DEFAULT_AREA, true),
                unfocused(window)).isEmpty());
    }

    private List<TaskRepository.TaskEntry> observe(final Set<Integer> owned,
            final TaskRepository.TaskEntry... tasks) {
        return tasks(mAdoption.observe(DISPLAY_ID, List.of(tasks), owned, true, task -> true));
    }

    private static List<TaskRepository.TaskEntry> tasks(
            final List<CaptionlessLaunchAdoption.Adoption> adopted) {
        return adopted.stream().map(CaptionlessLaunchAdoption.Adoption::task).toList();
    }

    private static TaskRepository.TaskEntry task(final int taskId, final String mode,
            final int areaId, final boolean focused) {
        return new TaskRepository.TaskEntry(taskId, taskId, DISPLAY_ID,
                "example.app" + taskId, "example.app" + taskId + "/.Main",
                "example.app" + taskId + "/.Main", mode, new Rect(0, 105, 3392, 2273),
                FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD, 240, false, true, focused, 0, areaId);
    }

    private static TaskRepository.TaskEntry unfocused(final TaskRepository.TaskEntry task) {
        return new TaskRepository.TaskEntry(task.rootTaskId, task.taskId, task.displayId,
                task.packageName, task.componentName, task.topActivityName, task.windowingMode,
                task.bounds, task.activityType, task.densityDpi, task.home, task.visible, false,
                task.userId, task.displayAreaFeatureId);
    }
}
