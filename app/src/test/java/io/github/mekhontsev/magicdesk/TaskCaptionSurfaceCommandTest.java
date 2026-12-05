package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.Map;

import org.junit.Test;

public final class TaskCaptionSurfaceCommandTest {
    @Test
    public void findsVisibleAndHiddenCaptionLayers() {
        final String dump = ""
                + "  Layer [42] Caption of Task=101#42\n"
                + "    invisible reason=nothing to draw\n"
                + "Layer [43] Caption of Task=102#43\n"
                + "    visible reason=buffer=1 frame=2\n"
                + "  Layer [44 mirrored from 9,] Caption of Task=101#44\n"
                + "    visible reason=buffer=2 frame=3\n"
                + "  Layer [45] Caption of Task=104#45\n"
                + "    invisible reason=nothing to draw\n";

        final Map<Integer, TaskCaptionSurfaceCommand.State> states =
                TaskCaptionSurfaceCommand.inspect(dump, 101, 102, 103, 104);

        assertEquals(TaskCaptionSurfaceCommand.State.VISIBLE, states.get(101));
        assertEquals(TaskCaptionSurfaceCommand.State.VISIBLE, states.get(102));
        assertEquals(TaskCaptionSurfaceCommand.State.ABSENT, states.get(103));
        assertEquals(TaskCaptionSurfaceCommand.State.HIDDEN, states.get(104));
    }

    @Test
    public void rejectsCaptionWithoutVisibilityBeforeAnotherLayer() {
        assertThrows(IllegalArgumentException.class,
                () -> TaskCaptionSurfaceCommand.inspect(
                        "  Layer [42] Caption of Task=101#42\n"
                                + "  Layer [43] unrelated app#43\n"
                                + "    visible reason=buffer=1\n",
                        101));
    }

    @Test
    public void rejectsCaptionWithoutVisibilityAtEndOfDump() {
        assertThrows(IllegalArgumentException.class,
                () -> TaskCaptionSurfaceCommand.inspect(
                        "  Layer [42] Caption of Task=101#42\n", 101));
    }

    @Test public void inputAndHierarchyAreNotCompositionEvidence() {
        final String dump = """
                Composition list (bottom to top)
                LayerStack=1
                  Layer [44 mirrored from 9,] Caption of Task=101#44
                    invisible reason=no buffer
                Input list
                LayerStack=1
                  Layer [44] Caption of Task=101#44
                    visible reason=input region
                Layer Hierarchy
                  Layer [52] Caption of Task=102#52
                """;
        final var states = TaskCaptionSurfaceCommand.inspect(dump, 101, 102);
        assertEquals(TaskCaptionSurfaceCommand.State.HIDDEN, states.get(101));
        assertEquals(TaskCaptionSurfaceCommand.State.ABSENT, states.get(102));
        for (String unknown : java.util.List.of("", "Permission Denial", "Input list\n  Layer [1] ignored")) {
            assertThrows(IllegalArgumentException.class, () -> TaskCaptionSurfaceCommand.inspect(unknown, 101));
        }
    }

    @Test
    public void parsesCommandResult() throws Exception {
        final Map<Integer, TaskCaptionSurfaceCommand.State> states =
                TaskCaptionSurfaceCommand.parseResult(
                        "caption-surface=hidden task=7\n"
                                + "caption-surface=absent task=8\n",
                        7, 8);

        assertEquals(TaskCaptionSurfaceCommand.State.HIDDEN, states.get(7));
        assertEquals(TaskCaptionSurfaceCommand.State.ABSENT, states.get(8));
    }
}
