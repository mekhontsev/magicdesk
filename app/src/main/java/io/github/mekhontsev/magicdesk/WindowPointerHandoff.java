package io.github.mekhontsev.magicdesk;

import android.util.Log;

/**
 * Moves the window a frame drag released on a shared edge once the pointer has crossed it.
 * {@link WindowEdgeDrag} owns which window that is and {@link WindowEdgeHandoff} its
 * placement; tasks move through the shared task mover.
 */
final class WindowPointerHandoff {
    private static final String TAG = "MagicDeskEdgeCrossing";

    private WindowPointerHandoff() {
    }

    /** Called only after the input route reached the neighbor of {@code source}. */
    static void carry(final DisplayArrangementSet set, final DisplayArrangement arrangement,
            final DisplayArrangementSet.Member source, final WindowEdgeDrag.Released drag, final int along) {
        final WindowEdgeHandoff.Decision decision =
                WindowEdgeHandoff.carry(arrangement, source.key(), drag.edge(), along, drag.window());
        final DisplayArrangementSet.Member target = decision == null ? null : set.byKey(decision.targetKey());
        if (target == null) return;
        TaskRepository.load(source.displayId(), snapshot -> {
            if (!snapshot.available) return;
            TaskRepository.TaskEntry entry = null;
            for (final TaskRepository.TaskEntry task : snapshot.tasks) {
                if (task != null && task.taskId == drag.taskId()) entry = task;
            }
            // The dragged task must still be a freeform window on the source display.
            if (entry == null || !entry.isFreeform() || !TaskRepository.isTransferable(entry)) return;
            Log.i(TAG, "window follows pointer task=" + entry.taskId + " display=" + source.displayId()
                    + " -> " + target.displayId() + " arrival=" + decision.arrivalEdge());
            TaskRepository.moveTaskToDisplay(entry, target.displayId(), null, decision.bounds(), result -> {
                if (!result.success) Log.w(TAG, "window move failed: " + result.message);
            });
        });
    }
}
