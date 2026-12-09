package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.List;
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

    private static final String FRAME =
            BuildConfig.APPLICATION_ID + "/" + WindowFrameActivity.class.getName();
    private static final ShellBounds TITLE = new ShellBounds(1096, 809, 2296, 880);
    private static final ShellBounds LEFT = new ShellBounds(1096, 880, 1112, 1553);
    private static final ShellBounds RIGHT = new ShellBounds(2280, 880, 2296, 1553);
    private static final ShellBounds BOTTOM = new ShellBounds(1096, 1553, 2296, 1569);

    @Test
    public void findsTheComposedTitleBarAndBorderWindowsOfAFrame() {
        final String dump = ""
                + "  Layer [65069] " + FRAME + "#65069\n"
                + "    visible reason= buffer=1 frame=7 color{< 0, 0, 0, 1 >}\n"
                + "    bounds={1096,809,880,2296} toDisplayTransform={ tx=1096.0000 ty=809.0000 }\n"
                + "  Layer [65073] MagicDesk window border#65073\n"
                + "    visible reason= buffer=2 frame=2 color{< 0, 0, 0, 1 >}\n"
                + "    bounds={1096,880,1553,1112} toDisplayTransform={ tx=1096.0000 ty=880.0000 }\n"
                + "  Layer [65074] MagicDesk window border#65074\n"
                + "    invisible reason=nothing to draw\n"
                + "    bounds={2280,880,1553,2296}\n"
                + "  Layer [65068] 8e6c0a0 " + FRAME + "#65068\n"
                + "    invisible reason=nothing to draw\n"
                + "    bounds={1096,809,1569,2296}\n"
                + "  Layer [70] com.example/com.example.Main#70\n"
                + "    visible reason= buffer=3 frame=1\n"
                + "    bounds={1096,1553,1569,2296}\n";

        final Map<ShellBounds, TaskCaptionSurfaceCommand.State> states =
                TaskCaptionSurfaceCommand.inspectFrame(dump, List.of(TITLE, LEFT, RIGHT, BOTTOM));

        assertEquals(TaskCaptionSurfaceCommand.State.VISIBLE, states.get(TITLE));
        assertEquals(TaskCaptionSurfaceCommand.State.VISIBLE, states.get(LEFT));
        assertEquals(TaskCaptionSurfaceCommand.State.HIDDEN, states.get(RIGHT));
        // Only an application's layer lies there, which is no frame window.
        assertEquals(TaskCaptionSurfaceCommand.State.ABSENT, states.get(BOTTOM));
    }

    @Test
    public void readsFrameLayerBoundsWithTheirLastEdgesInEitherOrder() {
        final String dump = ""
                + "  Layer [44 mirrored from 9,] " + FRAME + "#44\n"
                + "    visible reason= buffer=1 frame=2\n"
                + "    bounds={1096,809,2296,880}\n";

        assertEquals(TaskCaptionSurfaceCommand.State.VISIBLE,
                TaskCaptionSurfaceCommand.inspectFrame(dump, List.of(TITLE)).get(TITLE));
    }

    @Test
    public void parsesFrameCommandResult() throws Exception {
        final Map<ShellBounds, TaskCaptionSurfaceCommand.State> states =
                TaskCaptionSurfaceCommand.parseFrameResult(
                        "frame-surface=visible bounds=1096,809,2296,880\n"
                                + "frame-surface=hidden bounds=1096,880,1112,1553\n",
                        List.of(TITLE, LEFT));

        assertEquals(TaskCaptionSurfaceCommand.State.VISIBLE, states.get(TITLE));
        assertEquals(TaskCaptionSurfaceCommand.State.HIDDEN, states.get(LEFT));
        assertThrows(java.io.IOException.class,
                () -> TaskCaptionSurfaceCommand.parseFrameResult(
                        "frame-surface=visible bounds=1096,809,2296,880\n",
                        List.of(TITLE, LEFT)));
    }
}
