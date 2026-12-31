package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class DesktopSelfTestTasksTest {
    @Test
    public void scaledWindowUsesOnlyMatchingFootprintAndKeepsIndependentStackEvidence() {
        var logical = new android.graphics.Rect();
        logical.left = 1331;
        logical.top = 179;
        logical.right = 2604;
        logical.bottom = 1295;
        var task = new FrameworkTaskSnapshot(null, 50, 42, 0, 1, 5, 1, null, null,
                "example/.Main", "", "example", "example", -1, null, logical,
                false, false, null, null, 0, .8856533f, 320);
        var entry = new TaskStackParser.Entry(50, 42, 0, "example", "example/.Main", "",
                "freeform", "standard", new TaskStackParser.Bounds(1331, 179, 2604, 1295), true);
        var result = DesktopSelfTestTasks.withFootprint(entry, task);
        assertEquals(2458, result.bounds.right);
        assertEquals(1167, result.bounds.bottom);
        assertTrue(result.visible);
        assertEquals(entry.rootTaskId, result.rootTaskId);
        assertEquals(2604, entry.bounds.right);
        var moved = new TaskStackParser.Entry(50, 42, 2, "example", "example/.Main", "",
                "freeform", "standard", entry.bounds, true);
        assertTrue(DesktopSelfTestTasks.withFootprint(moved, task).bounds.isEmpty());
        task.logicalBounds.top = 60;
        assertTrue(DesktopSelfTestTasks.withFootprint(entry, task).bounds.isEmpty());
        assertTrue(DesktopSelfTestTasks.withFootprint(entry, null).bounds.isEmpty());
    }

    @Test
    public void displayRemovalRequiresObservableHierarchyAndTracksOnlyItsOwnPlanes() throws Exception {
        String root = "ACTIVITY MANAGER CONTAINERS (dumpsys activity containers)\n ROOT type=undefined\n";
        String other = root + " " + ShellFullscreenTaskPlanes.slotNamePrefix(10) + "0 type=undefined\n";
        assertFalse(DesktopSelfTestDisplayRemovalSuite.hasFullscreenTaskArea(1, other));
        assertTrue(DesktopSelfTestDisplayRemovalSuite.hasFullscreenTaskArea(1,
                other + " " + ShellFullscreenTaskPlanes.slotNamePrefix(1) + "2 type=undefined\n"));
        // ColorOS dumpsys starts with a time banner before the service's own header.
        assertTrue(DesktopSelfTestDisplayRemovalSuite.hasFullscreenTaskArea(1,
                "---- TIME 2026/12/9 06:33:56 ----\n" + root + " "
                        + ShellFullscreenTaskPlanes.slotNamePrefix(1) + "2 type=undefined\n"));
        assertFalse(DesktopSelfTestDisplayRemovalSuite.hasFullscreenTaskArea(1,
                "---- TIME 2026/12/9 06:33:56 ----\n" + other));
        for (String invalid : new String[] {"", "permission denied", "ACTIVITY MANAGER CONTAINERS",
                root + "DUMP TIMEOUT", "---- TIME 2026/12/9 06:33:56 ----\npermission denied ROOT type=",
                "---- ERROR ----\n" + root, "---- TIME truncated\n" + root}) {
            org.junit.Assert.assertThrows(java.io.IOException.class,
                    () -> DesktopSelfTestDisplayRemovalSuite.hasFullscreenTaskArea(1, invalid));
        }
    }

    @Test
    public void resolvesAbbreviatedActivityAgainstRequestedClassPackage() {
        String owner = DesktopSelfTestComponents.PACKAGE_NAME;
        String fixture = DesktopSelfTestComponents.FIXTURE_CLASS;
        assertTrue(DesktopSelfTestTasks.hasClass(owner + "/.DesktopSelfTestActivity", fixture));
        assertTrue(DesktopSelfTestTasks.hasClass(owner + "/" + fixture, fixture));
        assertFalse(DesktopSelfTestComponents.isFixtureComponent("com.other/" + fixture));
        assertFalse(DesktopSelfTestComponents.isFixtureComponent("com.other/.DesktopSelfTestActivity"));
    }

    @Test
    public void findsFixtureOnlyOnRequestedDisplay() {
        final String stack =
                "RootTask id=11 displayId=0\n"
                        + " configuration={mWindowingMode=fullscreen}\n"
                        + " taskId=21: io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity "
                        + "topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity} visible=true\n"
                        + "RootTask id=12 displayId=8\n"
                        + " configuration={mWindowingMode=freeform}\n"
                        + " taskId=22: io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity "
                        + "topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity} visible=true\n";

        assertEquals(22, DesktopSelfTestTasks.findTask(
                TaskStackParser.parse(stack), 8,
                "io.github.mekhontsev.magicdesk.DesktopSelfTestActivity").taskId);
        assertNull(DesktopSelfTestTasks.findTask(
                TaskStackParser.parse(stack), 3,
                "io.github.mekhontsev.magicdesk.DesktopSelfTestActivity"));
    }

    @Test
    public void recognizesPhoneDesktopHomeAsDesktopTask() {
        final String stack =
                "RootTask id=1 displayId=0\n"
                        + " configuration={mWindowingMode=fullscreen "
                        + "mActivityType=home}\n"
                        + " taskId=20: io.github.mekhontsev.magicdesk/"
                        + ".PhoneHomeActivity topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/"
                        + ".PhoneHomeActivity} "
                        + "visible=true\n";

        assertEquals(20, DesktopSelfTestTasks.findDesktopTaskOnAnyDisplay(
                TaskStackParser.parse(stack)).taskId);
    }

    @Test
    public void appliesPredicateAcrossMatchingFixtureTasks() {
        final String fixture =
                "io.github.mekhontsev.magicdesk.DesktopSelfTestActivity";
        final String stack =
                "RootTask id=12 displayId=8\n"
                        + " configuration={mWindowingMode=freeform}\n"
                        + " taskId=22: io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity} visible=true\n"
                        + "RootTask id=13 displayId=8\n"
                        + " configuration={mWindowingMode=freeform}\n"
                        + " taskId=23: io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity} visible=true\n";

        assertEquals(23, DesktopSelfTestTasks.findTask(
                TaskStackParser.parse(stack), 8, fixture, task -> task.taskId == 23).taskId);
    }

    @Test
    public void findsFrontVisibleTaskIncludingDesktopHost() {
        final String stack =
                "RootTask id=10 displayId=8\n"
                        + " configuration={mWindowingMode=fullscreen}\n"
                        + " taskId=20: io.github.mekhontsev.magicdesk/"
                        + ".DesktopActivity topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/.DesktopActivity} "
                        + "visible=true\n"
                        + "RootTask id=12 displayId=8\n"
                        + " configuration={mWindowingMode=freeform}\n"
                        + " taskId=22: io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity} visible=true\n"
                        + "RootTask id=13 displayId=8\n"
                        + " configuration={mWindowingMode=freeform}\n"
                        + " taskId=23: io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/"
                        + ".DesktopSelfTestActivity} visible=true\n";

        assertEquals(20, DesktopSelfTestTasks.findFrontTask(
                TaskStackParser.parse(stack), 8).taskId);
    }

    @Test
    public void ignoresStructuralFullscreenSlotAnchor() {
        final String stack =
                "RootTask id=12 displayId=8\n"
                        + " configuration={mWindowingMode=fullscreen}\n"
                        + " taskId=22: io.github.mekhontsev.magicdesk/"
                        + ".TaskAreaBackstopActivity "
                        + "topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/"
                        + ".TaskAreaBackstopActivity} visible=true\n"
                        + "RootTask id=10 displayId=8\n"
                        + " configuration={mWindowingMode=fullscreen}\n"
                        + " taskId=20: io.github.mekhontsev.magicdesk/"
                        + ".DesktopActivity topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/.DesktopActivity} "
                        + "visible=true\n";

        assertEquals(20, DesktopSelfTestTasks.findFrontTask(
                TaskStackParser.parse(stack), 8).taskId);
    }

    @Test
    public void ignoresDesktopChromeWhenFindingFrontApplication() {
        final String stack =
                "RootTask id=14 displayId=8\n"
                        + " configuration={mWindowingMode=fullscreen}\n"
                        + " taskId=24: io.github.mekhontsev.magicdesk/"
                        + ".DesktopChromeActivity "
                        + "topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/"
                        + ".DesktopChromeActivity} visible=true\n"
                        + "RootTask id=10 displayId=8\n"
                        + " configuration={mWindowingMode=fullscreen}\n"
                        + " taskId=20: io.github.mekhontsev.magicdesk/"
                        + ".DesktopActivity topActivity=ComponentInfo{"
                        + "io.github.mekhontsev.magicdesk/.DesktopActivity} "
                        + "visible=true\n";

        assertEquals(20, DesktopSelfTestTasks.findFrontTask(
                TaskStackParser.parse(stack), 8).taskId);
    }

}
