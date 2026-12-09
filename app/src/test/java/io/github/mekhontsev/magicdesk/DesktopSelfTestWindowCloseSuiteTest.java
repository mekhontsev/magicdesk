package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class DesktopSelfTestWindowCloseSuiteTest {
    /** A framed window: root 11 holds frame task 12 and application task 10; HOME is root 21. */
    private static final String STACK =
            "RootTask id=11 bounds=[100,200][1100,900] displayId=0 userId=0\n"
                    + "  configuration={mWindowingMode=multi-window}\n"
                    + "  taskId=12: io.github.mekhontsev.magicdesk/.WindowFrameActivity"
                    + " bounds=[100,200][1100,900] userId=0 visible=true"
                    + " topActivity=ComponentInfo{io.github.mekhontsev.magicdesk/"
                    + ".DesktopSelfTestActivity}\n"
                    + "  taskId=10: io.github.mekhontsev.magicdesk/.DesktopSelfTestActivity"
                    + " bounds=[108,250][1092,892] userId=0 visible=true"
                    + " topActivity=ComponentInfo{io.github.mekhontsev.magicdesk/"
                    + ".DesktopSelfTestActivity}\n"
                    + "RootTask id=21 bounds=[0,0][3392,2400] displayId=0 userId=0\n"
                    + "  configuration={mWindowingMode=fullscreen mActivityType=home}\n"
                    + "  taskId=21: io.github.mekhontsev.magicdesk/.PhoneHomeActivity"
                    + " bounds=[0,0][3392,2400] userId=0 visible=true"
                    + " topActivity=ComponentInfo{io.github.mekhontsev.magicdesk/"
                    + ".PhoneHomeActivity}\n";

    /**
     * The desktop shown over a fullscreen task: HOME root 21 lists first, window 30 is hidden
     * below it, and fullscreen task 40 stays visible in its plane, below both.
     */
    private static final String SHOWN =
            root(21, "fullscreen mActivityType=home", "PhoneHomeActivity", true)
                    + root(30, "freeform", "DesktopSelfTestActivity", false)
                    + root(40, "fullscreen", "DesktopSelfTestActivity", true);

    private static String root(
            final int taskId, final String configuration, final String activity,
            final boolean visible) {
        return "RootTask id=" + taskId + " bounds=[0,0][3392,2400] displayId=0 userId=0\n"
                + "  configuration={mWindowingMode=" + configuration + "}\n"
                + "  taskId=" + taskId + ": io.github.mekhontsev.magicdesk/." + activity
                + " bounds=[0,0][3392,2400] userId=0 visible=" + visible
                + " topActivity=ComponentInfo{io.github.mekhontsev.magicdesk/." + activity
                + "}\n";
    }

    @Test
    public void aTaskListedEarlierIsAbove() {
        // The visible fullscreen task is below the desktop host that covers it.
        assertEquals(1, DesktopSelfTestWindowCloseSuite.order(SHOWN, 0, 21, 40));
        assertEquals(0, DesktopSelfTestWindowCloseSuite.order(SHOWN, 0, 40, 21));
        assertEquals(1, DesktopSelfTestWindowCloseSuite.order(SHOWN, 0, 30, 40));
    }

    @Test
    public void onlyTasksListedOnTheDisplayAreOrdered() {
        assertEquals(-1, DesktopSelfTestWindowCloseSuite.order(SHOWN, 0, 21, 41));
        assertEquals(-1, DesktopSelfTestWindowCloseSuite.order(SHOWN, 0, 22, 40));
        assertEquals(-1, DesktopSelfTestWindowCloseSuite.order(SHOWN, 1, 21, 40));
        assertEquals(-1, DesktopSelfTestWindowCloseSuite.order("", 0, 21, 40));
        assertEquals(-1, DesktopSelfTestWindowCloseSuite.order(null, 0, 21, 40));
    }

    @Test
    public void listsAWindowsRootFrameAndApplication() {
        assertTrue(DesktopSelfTestWindowCloseSuite.lists(STACK, 11));
        assertTrue(DesktopSelfTestWindowCloseSuite.lists(STACK, 12));
        assertTrue(DesktopSelfTestWindowCloseSuite.lists(STACK, 10));
        assertTrue(DesktopSelfTestWindowCloseSuite.lists(STACK, 21));
    }

    @Test
    public void aTaskIsNotListedThroughAnotherNumber() {
        // Prefixes of listed ids, and the bounds, display and user numbers, name no task.
        assertFalse(DesktopSelfTestWindowCloseSuite.lists(STACK, 1));
        assertFalse(DesktopSelfTestWindowCloseSuite.lists(STACK, 2));
        assertFalse(DesktopSelfTestWindowCloseSuite.lists(STACK, 0));
        assertFalse(DesktopSelfTestWindowCloseSuite.lists(STACK, 100));
        assertFalse(DesktopSelfTestWindowCloseSuite.lists(STACK, 3392));
        assertFalse(DesktopSelfTestWindowCloseSuite.lists(STACK, 13));
    }

    @Test
    public void nothingIsListedWithoutATaskOrAList() {
        assertFalse(DesktopSelfTestWindowCloseSuite.lists(STACK, -1));
        assertFalse(DesktopSelfTestWindowCloseSuite.lists(null, 11));
        assertFalse(DesktopSelfTestWindowCloseSuite.lists("", 11));
    }
}
