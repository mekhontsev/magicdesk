package io.github.mekhontsev.magicdesk;

import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Moves the window whose title the pointer carried across a display edge.
 * See {@link WindowEdgeHandoff} for the decision; tasks move through the shared task mover.
 */
final class WindowPointerHandoff {
    private static final String TAG = "MagicDeskEdgeCrossing";
    // Title band measured from a window's top; covers Android's and firmware captions.
    private static final int CAPTION_DP = 48;

    private WindowPointerHandoff() {
    }

    static void onPointerCrossed(final DisplayArrangementSet set, final DisplayArrangement arrangement,
            final DisplayArrangementSet.Member source, final DisplayArrangement.Edge edge, final int along) {
        if (edge == DisplayArrangement.Edge.TOP) return;
        TaskRepository.load(source.displayId(), snapshot -> {
            if (!snapshot.available) return;
            // Snapshots list tasks topmost first.
            final List<WindowEdgeHandoff.Window> windows = new ArrayList<>();
            for (final TaskRepository.TaskEntry task : snapshot.tasks) {
                // Only freeform windows can be dragged; Desktop chrome and its background are not.
                if (task == null || !task.visible || !task.isFreeform() || task.bounds == null
                        || task.bounds.isEmpty()) {
                    continue;
                }
                windows.add(new WindowEdgeHandoff.Window(task.taskId, task.bounds.left, task.bounds.top,
                        task.bounds.right, task.bounds.bottom));
            }
            final int caption = Math.round(CAPTION_DP * source.densityDpi() / 160f);
            final WindowEdgeHandoff.Decision decision =
                    WindowEdgeHandoff.decide(arrangement, source.key(), edge, along, windows, caption);
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                Log.d(TAG, "window check display=" + source.displayId() + " edge=" + edge + " along=" + along
                        + " caption=" + caption + " windows=" + windows + " decision=" + decision);
            }
            if (decision == null) return;
            TaskRepository.TaskEntry entry = null;
            for (final TaskRepository.TaskEntry task : snapshot.tasks) {
                if (task != null && task.taskId == decision.taskId()) entry = task;
            }
            final DisplayArrangementSet.Member target = set.byKey(decision.targetKey());
            if (entry == null || target == null || !TaskRepository.isTransferable(entry)) return;
            Log.i(TAG, "window follows pointer task=" + entry.taskId + " display=" + source.displayId()
                    + " -> " + target.displayId() + " arrival=" + decision.arrivalEdge());
            TaskRepository.moveTaskToDisplay(entry, target.displayId(), null, decision.bounds(), result -> {
                if (!result.success) Log.w(TAG, "window move failed: " + result.message);
            });
        });
    }
}
