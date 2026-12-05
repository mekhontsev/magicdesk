package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;

import org.junit.Test;

public final class DesktopTaskTransferTest {
    @Test
    public void fullscreenTransferUsesExactTaskAndInheritsPhoneDensity() {
        final String command = TaskFullscreenMoveCommand.createMoveCommand(
                42, 3, 0, DesktopTaskDensity.INHERIT);

        assertTrue(command.contains("TaskFullscreenMoveCommand 42 3 0 0"));
    }

    @Test
    public void fullscreenTransferCarriesResolvedDensity() {
        final String command = TaskFullscreenMoveCommand.createMoveCommand(
                42, 0, 3, 200);

        assertTrue(command.contains("TaskFullscreenMoveCommand 42 0 3 200"));
    }

    @Test
    public void fullscreenTransferRejectsInvalidDisplayMove() {
        assertThrows(IllegalArgumentException.class,
                () -> TaskFullscreenMoveCommand.createMoveCommand(42, 3, 3, 0));
        assertThrows(IllegalArgumentException.class,
                () -> TaskFullscreenMoveCommand.createMoveCommand(42, -1, 0, 0));
    }

    @Test
    public void freeformTransferUsesAtomicTaskCommand() {
        final Rect bounds = bounds(20, 30, 800, 900);
        final String command = DesktopTaskTransfer.createFreeformCommand(
                42,
                0,
                3,
                bounds,
                null,
                DesktopTaskDensity.UNCHANGED);

        assertTrue(command.contains(
                "TaskDisplayAreaLaunchCommand move 42 0 3 "
                        + "20 30 800 900 -1"));
    }

    @Test
    public void freeformTransferCarriesResolvedDensity() {
        final String command = DesktopTaskTransfer.createFreeformCommand(
                42,
                0,
                3,
                bounds(20, 30, 800, 900),
                null,
                200);

        assertTrue(command.contains(
                "TaskDisplayAreaLaunchCommand move 42 0 3 "
                        + "20 30 800 900 200"));
    }

    @Test
    public void receiptBelongsToExactlyOneRequestedTaskAndMode() throws Exception {
        for (boolean freeform : new boolean[]{true, false}) {
            String prefix = freeform ? "task-freeform-move=" : "task-fullscreen-move=";
            String other = freeform ? "task-fullscreen-move=" : "task-freeform-move=";
            String receipt = prefix + "42";
            String observed = "transition-pixels=start:ff102030\r\n" + receipt + "\r\n";
            org.junit.Assert.assertEquals(observed, DesktopTaskTransfer.confirmMove(freeform, 42, observed));
            for (String invalid : new String[]{"", receipt + "0", other + "42", "detail: " + receipt,
                    receipt + "\n" + receipt, receipt + "\n" + other + "43"}) {
                assertThrows(java.io.IOException.class, () -> DesktopTaskTransfer.confirmMove(freeform, 42, invalid));
            }
        }
    }

    @Test
    public void transferRequiresDifferentDisplays() {
        assertThrows(
                IllegalArgumentException.class,
                () -> DesktopTaskTransfer.createFreeformCommand(
                        42,
                        3,
                        3,
                        bounds(20, 30, 800, 900),
                        null,
                        DesktopTaskDensity.UNCHANGED));
    }

    private static Rect bounds(
            final int left,
            final int top,
            final int right,
            final int bottom) {
        final Rect result = new Rect();
        result.left = left;
        result.top = top;
        result.right = right;
        result.bottom = bottom;
        return result;
    }
}
