package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

public final class TaskStackParserTest {
    @Test
    public void parsesTaskMetadataAndBounds() {
        final List<TaskStackParser.Entry> tasks =
                TaskStackParser.parse(
                        "RootTask id=17 bounds=[0,0][1920,1080] displayId=9\n"
                                + "  configuration={mWindowingMode=freeform "
                                + "mActivityType=standard}\n"
                                + "  taskId=42: com.example/.Main "
                                + "topActivity=ComponentInfo{com.example/.Main} "
                                + "visible=true bounds=[100,120][900,720]\n");

        assertEquals(1, tasks.size());
        final TaskStackParser.Entry task = tasks.get(0);
        assertEquals(17, task.rootTaskId);
        assertEquals(42, task.taskId);
        assertEquals(9, task.displayId);
        assertEquals("com.example", task.packageName);
        assertEquals("freeform", task.windowingMode);
        assertEquals(100, task.bounds.left);
        assertEquals(720, task.bounds.bottom);
        assertTrue(task.visible);
        assertFalse(task.isHome());
    }

    @Test
    public void keepsHomeTypeAndSkipsUnsafePackage() {
        final List<TaskStackParser.Entry> tasks =
                TaskStackParser.parse(
                        "RootTask id=1 displayId=0\n"
                                + " configuration={mWindowingMode=fullscreen "
                                + "mActivityType=home}\n"
                                + " taskId=2: io.github.launcher/.Home "
                                + "topActivity=ComponentInfo{io.github.launcher/.Home} "
                                + "visible=true\n"
                                + " taskId=3: bad;name/.Main "
                                + "topActivity=ComponentInfo{bad;name/.Main} "
                                + "visible=true\n");

        assertEquals(1, tasks.size());
        assertTrue(tasks.get(0).isHome());
    }

    private static final String FRAME =
            BuildConfig.APPLICATION_ID + "/" + WindowFrameActivity.class.getName();

    /** Every child line of a root reports the root's top activity, a frame's included. */
    private static String framedRoot(final String frameComponent) {
        return "RootTask id=3492 bounds=[1096,809][2296,1569] displayId=0 userId=0\n"
                + "  configuration={mWindowingMode=multi-window mActivityType=standard}\n"
                + "  taskId=3493: " + frameComponent + " bounds=[1096,809][2296,1569]"
                + " userId=0 visible=true topActivity=ComponentInfo{com.example/.Main}\n"
                + "  taskId=3457: com.example/.Main bounds=[1112,880][2280,1553]"
                + " userId=0 visible=true topActivity=ComponentInfo{com.example/.Main}\n";
    }

    @Test
    public void foldsAFrameIntoTheWindowItFrames() {
        final List<TaskStackParser.Entry> tasks = TaskStackParser.parse(framedRoot(FRAME)
                + "RootTask id=17 bounds=[0,0][1920,1080] displayId=0\n"
                + "  configuration={mWindowingMode=freeform mActivityType=standard}\n"
                + "  taskId=42: com.example/.Other "
                + "topActivity=ComponentInfo{com.example/.Other} "
                + "visible=true bounds=[100,120][900,720]\n");

        assertEquals(2, tasks.size());
        final TaskStackParser.Entry framed = tasks.get(0);
        assertEquals(3457, framed.taskId);
        assertEquals(3492, framed.rootTaskId);
        assertEquals(3493, framed.frameTaskId);
        assertTrue(framed.isFramedWindow());
        assertEquals("multi-window", framed.windowingMode);
        assertEquals(1096, framed.bounds.left);
        assertEquals(809, framed.bounds.top);
        assertEquals(2296, framed.bounds.right);
        assertEquals(1569, framed.bounds.bottom);
        assertEquals(1112, framed.contentBounds.left);
        assertEquals(880, framed.contentBounds.top);
        assertEquals(new WindowFrameGeometry(71, 16), framed.frameGeometry());

        final TaskStackParser.Entry other = tasks.get(1);
        assertEquals(42, other.taskId);
        assertEquals(-1, other.frameTaskId);
        assertFalse(other.isFramedWindow());
        assertNull(other.frameGeometry());
        assertEquals(100, other.contentBounds.left);
        assertEquals(720, other.contentBounds.bottom);
    }

    @Test
    public void aFrameWhoseApplicationLeftIsNoTask() {
        assertTrue(TaskStackParser.parse(
                "RootTask id=3492 bounds=[1096,809][2296,1569] displayId=0 userId=0\n"
                        + "  configuration={mWindowingMode=multi-window mActivityType=standard}\n"
                        + "  taskId=3493: " + FRAME + " bounds=[1096,809][2296,1569]"
                        + " userId=0 visible=true topActivity=ComponentInfo{" + FRAME + "}\n")
                .isEmpty());
    }

    @Test
    public void anotherPackagesActivityNamedLikeTheFrameIsAnApplication() {
        final List<TaskStackParser.Entry> tasks = TaskStackParser.parse(
                framedRoot("com.example/" + WindowFrameActivity.class.getName()));

        assertEquals(2, tasks.size());
        for (final TaskStackParser.Entry task : tasks) {
            assertEquals(-1, task.frameTaskId);
            assertNull(task.frameGeometry());
        }
    }
}
