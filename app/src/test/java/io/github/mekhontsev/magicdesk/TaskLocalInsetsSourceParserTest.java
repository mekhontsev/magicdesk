package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public final class TaskLocalInsetsSourceParserTest {
    private static TaskLocalInsetsSourceParser.CaptionSource findCaptionSource(String dump, int taskId) {
        return TaskLocalInsetsSourceParser.findCaptionSources(dump, java.util.Set.of(taskId)).get(taskId);
    }

    private static int findCaptionSourceId(String dump, int taskId) {
        var source = findCaptionSource(dump, taskId);
        return source == null ? TaskLocalInsetsSourceParser.NO_SOURCE_ID : source.sourceId;
    }

    @Test public void batchKeepsFirstSourcePerTaskAndIsolatesMalformedIds() {
        var sources = TaskLocalInsetsSourceParser.findCaptionSources("""
                * Task{a #5 type=standard}
                  InsetsSource id=100000002 type=captionBar
                  InsetsSource id=22 type=captionBar
                * Task{b #8 type=standard}
                  InsetsSource id=11 type=captionBar
                * Task{c #7 type=standard}
                  InsetsSource id=33 type=captionBar
                * Task{d #8 type=standard}
                  InsetsSource id=44 type=captionBar
                """, java.util.Set.of(5, 7, 8, 9));
        assertEquals(java.util.Set.of(7, 8), sources.keySet());
        assertEquals(0x11, sources.get(8).sourceId);
        assertEquals(0x33, sources.get(7).sourceId);
    }

    @Test
    public void findsCaptionSourceOwnedByRequestedTask() {
        final String dump =
                "* Task{aaa #41 type=standard mode=freeform}\n"
                        + "  2 LocalInsetsSources\n"
                        + "    InsetsSource id=11110002 type=captionBar "
                        + "frame=[0,0][10,10]\n"
                        + "* Task{bbb #42 type=standard mode=freeform}\n"
                        + "  FreeformWrTaskInfo{ taskId=42 }\n"
                        + "  2 LocalInsetsSources\n"
                        + "    InsetsSource id=986a0002 type=captionBar "
                        + "frame=[240,80][1680,120]\n"
                        + "    InsetsSource id=986a0005 "
                        + "type=mandatorySystemGestures\n";
        assertEquals(
                0x986a0002,
                findCaptionSourceId(dump, 42));
        final TaskLocalInsetsSourceParser.CaptionSource source =
                findCaptionSource(dump, 42);
        assertNotNull(source);
        assertNotNull(source.frame);
        assertEquals(240, source.frame.left);
        assertEquals(80, source.frame.top);
        assertEquals(1440, source.frame.width());
        assertEquals(40, source.frame.height());
    }

    @Test
    public void continuesAcrossRepeatedTaskSections() {
        assertEquals(
                0x03070002,
                findCaptionSourceId(
                        "* Task{aaa #9 type=standard mode=freeform}\n"
                                + "  bounds=[0,0][100,100]\n"
                                + "* Task{bbb #10 type=standard mode=freeform}\n"
                                + "  InsetsSource id=11110002 type=captionBar\n"
                                + "* Task{aaa #9 type=standard mode=freeform}\n"
                                + "  InsetsSource id=03070002 type=captionBar\n",
                        9));
    }

    @Test
    public void ignoresSourcesOutsideRequestedTask() {
        assertEquals(
                TaskLocalInsetsSourceParser.NO_SOURCE_ID,
                findCaptionSourceId(
                        "* Task{aaa #7 type=standard mode=fullscreen}\n"
                                + "  bounds=[0,0][1920,1080]\n"
                                + "* Task{bbb #8 type=standard mode=freeform}\n"
                                + "  InsetsSource id=12340002 type=captionBar\n",
                        7));
    }

    @Test
    public void malformedCoordinatesDoNotBecomeSyntheticZeroes() {
        final TaskLocalInsetsSourceParser.CaptionSource source =
                findCaptionSource(
                        "* Task{aaa #7 type=standard mode=freeform}\n"
                                + "  InsetsSource id=12340002 type=captionBar "
                                + "frame=[2147483648,0][800,40]\n",
                        7);

        assertNotNull(source);
        assertEquals(0x12340002, source.sourceId);
        assertNull(source.frame);
    }

    @Test
    public void rejectsMalformedInput() {
        assertEquals(
                TaskLocalInsetsSourceParser.NO_SOURCE_ID,
                findCaptionSourceId(
                        "* Task{aaa #7 type=standard mode=freeform}\n"
                                + "  InsetsSource id=not-hex type=captionBar\n",
                        7));
        assertEquals(
                TaskLocalInsetsSourceParser.NO_SOURCE_ID,
                findCaptionSourceId(null, 7));
    }
}
