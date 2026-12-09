package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Selects the applications that a Desktop window without Android's caption starts, so that they
 * join Desktop as windows.
 *
 * <p>Android lets a new task inherit the windowing mode of a fullscreen or freeform source only.
 * A task that a freeform window starts therefore opens as a window, but one that a captionless
 * window or a window MagicDesk frames starts opens fullscreen in the display's default task area,
 * outside Desktop: both are MULTI_WINDOW. Android does not report which activity started a task:
 * a new application task that opens there while such a window has focus is attributed to that
 * window, including one that a notification starts at that moment. A launch that Desktop placed
 * outside its workspace on purpose is not.
 */
final class CaptionlessLaunchAdoption {
    /** A task that opened outside Desktop, and the window it is attributed to. */
    record Adoption(TaskRepository.TaskEntry task, TaskRepository.TaskEntry source) { }

    private Set<Integer> mKnownTaskIds;
    private TaskRepository.TaskEntry mSource;

    /**
     * Observes a task snapshot of the Desktop display and returns the tasks that appeared since
     * the previous snapshot and join Desktop, topmost first. The first snapshot adopts nothing:
     * its tasks predate the observation.
     *
     * @param available whether Desktop presents windows without Android's caption
     * @param eligible whether Desktop may adopt a task: it belongs to Desktop's profile and was
     *     not placed outside the workspace on purpose
     */
    synchronized List<Adoption> observe(final int displayId,
            final List<TaskRepository.TaskEntry> tasks, final Set<Integer> ownedTaskIds,
            final boolean available, final Predicate<TaskRepository.TaskEntry> eligible) {
        final Set<Integer> known = new HashSet<>();
        final List<Adoption> adopted = new ArrayList<>();
        boolean focusObserved = false;
        TaskRepository.TaskEntry focus = null;
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task == null || task.displayId != displayId) continue;
            known.add(task.taskId);
            final boolean owned = ownedTaskIds.contains(task.taskId);
            if (!focusObserved && task.active) {
                focusObserved = true;
                focus = owned && startsTasksOutsideDesktop(task) ? task : null;
            }
            if (available && mSource != null && mKnownTaskIds != null
                    && !mKnownTaskIds.contains(task.taskId) && !owned
                    && opensOutsideDesktop(task) && eligible.test(task)) {
                adopted.add(new Adoption(task, mSource));
            }
        }
        mKnownTaskIds = known;
        // An adopted task keeps focus and becomes a window like its source, which therefore stays
        // the source. A snapshot without a focused task, such as one taken during a transition,
        // says nothing about the source.
        if (adopted.isEmpty()) {
            if (!available) mSource = null;
            else if (focusObserved) mSource = focus;
        }
        return adopted;
    }

    /** A Desktop window whose new tasks Android opens outside Desktop: it has no Android caption. */
    static boolean startsTasksOutsideDesktop(final TaskRepository.TaskEntry window) {
        return window.isCaptionlessWindow() || window.isFramedWindow();
    }

    /** Whether a task opened where a task started from such a window opens. */
    static boolean opensOutsideDesktop(final TaskRepository.TaskEntry task) {
        return task.isFullscreen() && !task.home && task.rootTaskId == task.taskId
                && task.displayAreaFeatureId
                        == TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId();
    }

    synchronized void reset() {
        mKnownTaskIds = null;
        mSource = null;
    }
}
