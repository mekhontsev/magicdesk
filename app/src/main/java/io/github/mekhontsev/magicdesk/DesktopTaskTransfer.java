package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.view.Display;

import java.io.IOException;

/**
 * Executes cross-display task transfers through their mode-specific protocol. A freeform transfer
 * to a Desktop that frames its windows arrives in its frame, through the Desktop's observer.
 */
final class DesktopTaskTransfer {
    private DesktopTaskTransfer() {
    }

    static void moveFreeform(
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final Rect freeformBounds,
            final int densityDpi) throws IOException {
        moveFreeform(
                taskId,
                sourceDisplayId,
                targetDisplayId,
                freeformBounds,
                null,
                densityDpi);
    }

    static String moveFreeform(
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final Rect freeformBounds,
            final DesktopTransitionSurfaceProbe.Reference surfaceReference,
            final int densityDpi)
            throws IOException {
        requireTransfer(taskId, sourceDisplayId, targetDisplayId);
        requireDesktopTarget(targetDisplayId);
        requireFreeformBounds(freeformBounds);
        if (framesWindows(targetDisplayId)) {
            // The Desktop's privileged observer owns its window frames. Its transfer moves the
            // task into a frame prepared on the destination, which the same CHANGE shows: the
            // task never appears there as a freeform window with Android's caption.
            return confirmMove(true, taskId, MagicDeskRuntime.transferWindowedTask(
                    targetDisplayId,
                    taskId,
                    sourceDisplayId,
                    freeformBounds,
                    surfaceReference,
                    densityDpi));
        }
        return confirmMove(true, taskId, ShellAccess.run(createFreeformCommand(
                taskId,
                sourceDisplayId,
                targetDisplayId,
                freeformBounds,
                surfaceReference,
                densityDpi)));
    }

    /** Whether the Desktop of {@code displayId} frames its windows with MagicDesk's frame. */
    private static boolean framesWindows(final int displayId) {
        final WindowFraming framing = MagicDeskRuntime.windowFraming(displayId);
        return framing != null && framing.style() != null;
    }

    static void moveFullscreen(
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final int densityDpi) throws IOException {
        requireTransfer(taskId, sourceDisplayId, targetDisplayId);
        DesktopDisplayCatalog.require(targetDisplayId, null);
        confirmMove(false, taskId, ShellAccess.run(TaskFullscreenMoveCommand.createMoveCommand(
                taskId,
                sourceDisplayId,
                targetDisplayId,
                densityDpi)));
    }

    static String confirmMove(boolean freeform, int taskId, String output) throws IOException {
        final String expected = (freeform ? "task-freeform-move=" : "task-fullscreen-move=") + taskId;
        boolean confirmed = false;
        for (var lines = output.lines().iterator(); lines.hasNext();) {
            final String line = lines.next();
            if (line.startsWith("task-freeform-move=") || line.startsWith("task-fullscreen-move=")) {
                if (confirmed || !line.equals(expected))
                    throw new IOException("Unexpected task move receipt: " + line + "; expected " + expected);
                confirmed = true;
            }
        }
        if (!confirmed) throw new IOException("Task move returned no receipt: " + expected);
        return output;
    }

    static String createFreeformCommand(
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final Rect freeformBounds,
            final DesktopTransitionSurfaceProbe.Reference surfaceReference,
            final int densityDpi) {
        requireTransfer(taskId, sourceDisplayId, targetDisplayId);
        requireFreeformBounds(freeformBounds);
        return surfaceReference == null
                ? TaskDisplayAreaLaunchCommand.createMoveCommand(
                        taskId,
                        sourceDisplayId,
                        targetDisplayId,
                        freeformBounds,
                        densityDpi)
                : TaskDisplayAreaLaunchCommand.createObservedMoveCommand(
                        taskId,
                        sourceDisplayId,
                        targetDisplayId,
                        freeformBounds,
                        surfaceReference,
                        densityDpi);
    }

    private static void requireTransfer(
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId) {
        if (taskId < 0 || sourceDisplayId < 0 || targetDisplayId < 0
                || sourceDisplayId == targetDisplayId) {
            throw new IllegalArgumentException("invalid task transfer");
        }
    }

    private static void requireDesktopTarget(final int targetDisplayId)
            throws IOException {
        if (targetDisplayId != Display.DEFAULT_DISPLAY
                && !DesktopDisplayDrivers.hasActiveWorkspace(
                        targetDisplayId)) {
            throw new IOException(
                    "target desktop workspace is unavailable on display "
                            + targetDisplayId);
        }
    }

    private static void requireFreeformBounds(final Rect bounds) {
        if (bounds == null
                || bounds.right <= bounds.left
                || bounds.bottom <= bounds.top) {
            throw new IllegalArgumentException(
                    "freeform transfer requires bounds");
        }
    }
}
