package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class TaskInputWindowParserTest {
    /** The input windows of display 155, as the dispatcher lists them in its state. */
    private static final String DISPLAY_155 =
            "  Display: 155\n"
                    + "    Windows:\n"
                    + "      1: name=Embedded{DragResizeInputListener of Surface("
                    + "name=Decor container of Task=6362)/@0x2abee7d}, id=49776, "
                    + "displayId=155, inputConfig=NOT_FOCUSABLE | TRUSTED_OVERLAY | SPY, "
                    + "alpha=1, frame=[340,240][1140,840], globalScale=0, "
                    + "touchableRegion=[316,216][364,230]|[1116,216][1164,230], "
                    + "ownerPid=16659, ownerUid=10454, dispatchingTimeout=8000ms, "
                    + "token=0xb4000076784b4010, touchOcclusionMode=BLOCK_UNTRUSTED\n"
                    + "      2: name=Embedded{Caption of Task=6362}, id=49778, "
                    + "displayId=155, inputConfig=NOT_FOCUSABLE | TRUSTED_OVERLAY, "
                    + "alpha=1, frame=[340,240][1140,280], globalScale=0, "
                    + "touchableRegion=[340,240][1140,280], ownerPid=16659, "
                    + "ownerUid=10454, dispatchingTimeout=8000ms, "
                    + "token=0xb40000767847a510, touchOcclusionMode=BLOCK_UNTRUSTED\n"
                    + "      3: name=Maximize Menu for Task=6362, id=49780, "
                    + "displayId=155, inputConfig=TRUSTED_OVERLAY, alpha=1, "
                    + "frame=[824,280][1080,388], globalScale=0, "
                    + "touchableRegion=[824,280][1080,388], ownerPid=16659, "
                    + "ownerUid=1000, dispatchingTimeout=8000ms, "
                    + "token=0xb40000767847b120, touchOcclusionMode=BLOCK_UNTRUSTED\n";
    private static final String DUMP = "Input Dispatcher State:\n" + DISPLAY_155;

    @Test
    public void parsesCaptionInputWindow() {
        final TaskInputWindowParser.Entry entry =
                TaskInputWindowParser.findCaption(DUMP, 6362);

        assertNotNull(entry);
        assertEquals(155, entry.displayId);
        assertEquals("[340,240][1140,280]", entry.frame.toString());
        assertTrue(entry.hasConfig("TRUSTED_OVERLAY"));
        assertFalse(entry.hasConfig("NOT_VISIBLE"));
        assertTrue(entry.hasInputChannel());
        assertTrue(entry.hasTouchableRegion());
        assertEquals("0xb40000767847a510", entry.token);
    }

    @Test
    public void parsesResizeInputWindow() {
        final TaskInputWindowParser.Entry entry =
                TaskInputWindowParser.findResize(DUMP, 6362);

        assertNotNull(entry);
        assertEquals(155, entry.displayId);
        assertEquals("[340,240][1140,840]", entry.frame.toString());
        assertTrue(entry.hasConfig("SPY"));
        assertTrue(entry.hasInputChannel());
        assertTrue(entry.hasTouchableRegion());
    }

    @Test
    public void parsesMaximizeMenuInputWindow() {
        final TaskInputWindowParser.Entry entry =
                TaskInputWindowParser.findMaximizeMenu(DUMP, 6362);

        assertNotNull(entry);
        assertEquals(155, entry.displayId);
        assertEquals("[824,280][1080,388]", entry.frame.toString());
        assertTrue(entry.hasInputChannel());
        assertTrue(entry.hasTouchableRegion());
    }

    @Test
    public void parsesEmbeddedMaximizeMenuInputWindow() {
        final TaskInputWindowParser.Entry entry =
                TaskInputWindowParser.findMaximizeMenu(
                        DUMP.replace(
                                "name=Maximize Menu for Task=6362",
                                "name=Embedded{Maximize Menu for Task=6362}"),
                        6362);

        assertNotNull(entry);
        assertEquals(155, entry.displayId);
    }

    @Test
    public void maximizeMenuRequiresTheExactTaskId() {
        assertNull(TaskInputWindowParser.findMaximizeMenu(DUMP, 636));
        assertNull(TaskInputWindowParser.findMaximizeMenu(
                DUMP.replace("name=Maximize Menu for Task=6362",
                        "name=Embedded{Maximize Menu for Task=6362}"),
                636));
    }

    @Test
    public void ignoresCaptionResizeAndMenuWindowsFromLastAnr() {
        final String dump = "Input Dispatcher State:\n"
                + "  Display: 155\n"
                + "    Windows: <none>\n"
                + "\n"
                + "Input Dispatcher State at time of last ANR:\n" + DISPLAY_155;

        assertNull(TaskInputWindowParser.findCaption(dump, 6362));
        assertNull(TaskInputWindowParser.findResize(dump, 6362));
        assertNull(TaskInputWindowParser.findMaximizeMenu(dump, 6362));
    }

    @Test
    public void ignoresInputWindowsClonedToMirrorDisplay() {
        final String mirrored = DUMP.replace(
                "displayId=155, inputConfig=",
                "displayId=265, inputConfig=CLONE | ") + DISPLAY_155;

        assertEquals(155,
                TaskInputWindowParser.findCaption(mirrored, 6362).displayId);
        assertEquals(155,
                TaskInputWindowParser.findResize(mirrored, 6362).displayId);
        assertEquals(155,
                TaskInputWindowParser.findMaximizeMenu(mirrored, 6362).displayId);
    }

    @Test
    public void ignoresOtherTasksAndMalformedWindows() {
        assertNull(TaskInputWindowParser.findCaption(DUMP, 99));
        assertNull(TaskInputWindowParser.findResize(
                "Input Dispatcher State:\n"
                        + "      1: name=Embedded{DragResizeInputListener of Surface("
                        + "name=Decor container of Task=6362)/@0x1}, "
                        + "displayId=bad, frame=[0,0][1,1]\n",
                6362));
        assertNull(TaskInputWindowParser.findMaximizeMenu(DUMP, 99));
    }

    @Test
    public void rejectsNullInputChannelToken() {
        final TaskInputWindowParser.Entry entry =
                TaskInputWindowParser.findCaption(
                        DUMP.replace("token=0xb40000767847a510",
                                "token=0x0"),
                        6362);

        assertNotNull(entry);
        assertFalse(entry.hasInputChannel());
    }

    @Test
    public void identifiesCurrentFocusedTaskAndIgnoresStaleAnrState() {
        final String focusDump =
                "Input Dispatcher State:\n"
                        + "  FocusedApplications:\n"
                        + "    displayId=155, name='ActivityRecord{123 u0 "
                        + "example/.Editor t6362}', dispatchingTimeout=8000ms\n"
                        + "  FocusedWindows:\n"
                        + "    displayId=155, name='abc example/.Editor'\n"
                        + "  FocusRequests:\n"
                        + "Input Dispatcher State at time of last ANR:\n"
                        + "  FocusedApplications:\n"
                        + "    displayId=155, name='ActivityRecord{456 u0 "
                        + "example/.Editor t99}', dispatchingTimeout=8000ms\n"
                        + "  FocusedWindows:\n"
                        + "    displayId=155, name='def example/.Editor'\n"
                        + "  FocusRequests:\n";

        assertTrue(TaskInputWindowParser.isTaskFocused(
                focusDump, 155, 6362));
        assertFalse(TaskInputWindowParser.isTaskFocused(
                focusDump, 155, 99));
        assertFalse(TaskInputWindowParser.isTaskFocused(
                focusDump, 0, 6362));
    }

    @Test
    public void requiresFocusedWindowOnTargetDisplay() {
        final String focusDump =
                "Input Dispatcher State:\n"
                        + "  FocusedApplications:\n"
                        + "    displayId=155, name='ActivityRecord{123 u0 "
                        + "example/.Editor t6362}', dispatchingTimeout=8000ms\n"
                        + "  FocusedWindows: <none>\n"
                        + "  FocusRequests:\n";

        assertFalse(TaskInputWindowParser.isTaskFocused(
                focusDump, 155, 6362));
    }

    @Test
    public void readsFocusedDisplayWithoutConfusingRememberedApplications() {
        final String dump = "Input Dispatcher State:\n"
                + "  FocusedDisplayId: 0\n"
                + "  FocusedApplications:\n"
                + "    displayId=50, name='ActivityRecord{123 u0 example/.App t42}'\n"
                + "  FocusedWindows:\n"
                + "    displayId=0, name='abc example/.Phone'\n"
                + "  FocusRequests:\n"
                + "Input Dispatcher State at time of last ANR:\n"
                + "  FocusedDisplayId: 50\n";

        assertEquals(0, TaskInputWindowParser.findFocusedDisplayId(dump));
        assertEquals(50, TaskInputWindowParser.findFocusedDisplayId(
                dump.replace("FocusedDisplayId: 0", "FocusedDisplayId: 50")));
        assertEquals(-1, TaskInputWindowParser.findFocusedDisplayId(
                dump.replace("  FocusedDisplayId: 0\n", "")));
        assertEquals(-1, TaskInputWindowParser.findFocusedDisplayId(
                dump.replace("FocusedDisplayId: 0", "FocusedDisplayId: bad")));
        assertEquals(-1, TaskInputWindowParser.findFocusedDisplayId(
                dump + "[MagicDesk: command output truncated]"));
        assertEquals(-1, TaskInputWindowParser.findFocusedDisplayId(null));
    }

    @Test
    public void usesFocusedWindowTaskWhenFocusedApplicationIsStale() {
        final String focusDump =
                "Input Dispatcher State:\n"
                        + "  FocusedApplications:\n"
                        + "    displayId=155, name='ActivityRecord{123 u0 "
                        + "magicdesk/.DesktopActivity t12}', "
                        + "dispatchingTimeout=8000ms\n"
                        + "  FocusedWindows:\n"
                        + "    displayId=155, name='abc example/.Editor'\n"
                        + "  FocusRequests:\n"
                        + "  Display: 155\n"
                        + "    Windows:\n"
                        + "      0: name=abc example/.Editor, id=42, "
                        + "displayId=155, inputConfig=0x0, alpha=1, "
                        + "applicationInfo.name=ActivityRecord{456 u0 "
                        + "example/.Editor t6362}, applicationInfo.token=x\n";

        assertTrue(TaskInputWindowParser.isTaskFocused(
                focusDump, 155, 6362));
        assertEquals(12, TaskInputWindowParser.readWindowSnapshot(focusDump)
                .focusedWindow(155).applicationTaskId);
        assertFalse(TaskInputWindowParser.isTaskFocused(
                focusDump, 155, 12));
        assertEquals(6362,
                TaskInputWindowParser.findFocusedTaskId(focusDump, 155));
        assertEquals(-1,
                TaskInputWindowParser.findFocusedTaskId(focusDump, 0));
        assertEquals(
                "focusedDisplay=-1, applicationTask=12, windowTask=6362, focusedWindow=true, "
                        + "chars=" + focusDump.length()
                        + ", truncated=false",
                TaskInputWindowParser.describeFocus(focusDump, 155));
    }

    @Test
    public void doesNotGuessFocusedTaskWithoutWindowMapping() {
        final String focusDump =
                "Input Dispatcher State:\n"
                        + "  FocusedApplications:\n"
                        + "    displayId=155, name='ActivityRecord{123 u0 "
                        + "example/.Editor t6362}', dispatchingTimeout=8000ms\n"
                        + "  FocusedWindows:\n"
                        + "    displayId=155, name='abc example/.Editor'\n"
                        + "  FocusRequests:\n";

        assertTrue(TaskInputWindowParser.isTaskFocused(
                focusDump, 155, 6362));
        assertEquals(-1,
                TaskInputWindowParser.findFocusedTaskId(focusDump, 155));
    }

    @Test
    public void mapsFocusedWindowWithoutTextTitle() {
        final String focusDump =
                "Input Dispatcher State:\n"
                        + "  FocusedApplications:\n"
                        + "  FocusedWindows:\n"
                        + "    displayId=155, name='abc'\n"
                        + "  FocusRequests:\n"
                        + "  Display: 155\n"
                        + "    Windows:\n"
                        + "      0: name=abc, id=42, displayId=155, "
                        + "inputConfig=0x0, alpha=1, "
                        + "applicationInfo.name=ActivityRecord{456 u0 "
                        + "example/.Editor t6362}, applicationInfo.token=x\n";

        assertEquals(6362,
                TaskInputWindowParser.findFocusedTaskId(focusDump, 155));
    }

    @Test
    public void exposesFocusedCrashDialogSeparatelyFromFocusedApplication() {
        final String focusDump =
                "Input Dispatcher State:\n"
                        + "  FocusedApplications:\n"
                        + "    displayId=20, name='ActivityRecord{123 u0 "
                        + "com.example.game/.MainActivity t42}', "
                        + "dispatchingTimeout=8000ms\n"
                        + "  FocusedWindows:\n"
                        + "    displayId=20, name='error1 Application Error: "
                        + "com.example.game'\n"
                        + "  FocusRequests:\n"
                        + "  Display: 20\n"
                        + "    Windows:\n"
                        + "      0: name=error1 Application Error: "
                        + "com.example.game, id=1, displayId=20, "
                        + "inputConfig=0x0, alpha=1, "
                        + "applicationInfo.name=, applicationInfo.token=<null>, "
                        + "ownerPid=1000, ownerUid=1000, token=x\n"
                        + "      1: name=app1 com.example.game/.MainActivity, "
                        + "id=2, displayId=20, inputConfig=0x0, alpha=1, "
                        + "applicationInfo.name=ActivityRecord{123 u0 "
                        + "com.example.game/.MainActivity t42}, "
                        + "applicationInfo.token=x, ownerPid=4321, "
                        + "ownerUid=10123, token=y\n"
                        + "Input Dispatcher State at time of last ANR:\n"
                        + "  FocusedWindows:\n"
                        + "    displayId=20, name='stale old/.Main'\n";

        final TaskInputWindowParser.WindowSnapshot snapshot =
                TaskInputWindowParser.readWindowSnapshot(focusDump);
        final TaskInputWindowParser.FocusedWindow focused =
                snapshot.focusedWindow(20);

        assertTrue(snapshot.available);
        assertNotNull(focused);
        assertEquals(-1, focused.taskId);
        assertEquals(42, focused.applicationTaskId);
        assertEquals("com.example.game", focused.packageName);
        assertEquals("crash_dialog", focused.kind);
        assertFalse(TaskInputWindowParser.isTaskFocused(focusDump, 20, 42));
        assertEquals(1, snapshot.systemDialogs().size());
        assertTrue(snapshot.hasFocusedErrorDialogForApplication("com.example.game", uid -> uid == 10123));
        assertFalse(snapshot.hasFocusedErrorDialogForApplication("com.example.game", uid -> uid == 1000));
        assertFalse(snapshot.hasFocusedErrorDialogForApplication("com.example.other", uid -> true));
        assertFalse(TaskInputWindowParser.readWindowSnapshot(focusDump.replace("t42}", "t-1}"))
                .hasFocusedErrorDialogForApplication("com.example.game", uid -> true));
        assertEquals(4321,
                snapshot.processWindow(
                        20, 42, "com.example.game").ownerPid);
    }

    @Test
    public void rememberedApplicationDoesNotOverrideSystemDialogFocus() {
        for (final String title : new String[] {
                "Application Error: com.example.game",
                "Application Not Responding: com.example.game",
                "System permission prompt"}) {
            final String dump = "Input Dispatcher State:\n"
                    + "  FocusedApplications:\n"
                    + "    displayId=20, name='ActivityRecord{123 u0 com.example.game/.Main t42}'\n"
                    + "  FocusedWindows:\n"
                    + "    displayId=20, name='dialog " + title + "'\n"
                    + "  FocusRequests:\n"
                    + "  Display: 20\n"
                    + "    Windows:\n"
                    + "      0: name=dialog " + title + ", id=1, displayId=20, "
                    + "inputConfig=0x0, alpha=1, applicationInfo.name=, "
                    + "ownerPid=1000, ownerUid=1000, token=x\n";
            assertTrue(TaskInputWindowParser.readWindowSnapshot(dump)
                    .focusedWindow(20).isSystemDialog());
            assertFalse(TaskInputWindowParser.isTaskFocused(dump, 20, 42));
        }
    }

    @Test
    public void errorDialogFocusIsRecognizedWithoutAWindowMapping() {
        final String dump = "Input Dispatcher State:\n"
                + "  FocusedApplications:\n"
                + "    displayId=20, name='ActivityRecord{123 u0 com.example.game/.Main t42}'\n"
                + "  FocusedWindows:\n"
                + "    displayId=20, name='dialog Application Error: com.example.game'\n"
                + "  FocusRequests:\n";
        assertFalse(TaskInputWindowParser.isTaskFocused(dump, 20, 42));
    }

    @Test
    public void doesNotTreatUnfocusedSystemOverlaysAsDialogs() {
        final String focusDump =
                "Input Dispatcher State:\n"
                        + "  FocusedApplications:\n"
                        + "  FocusedWindows:\n"
                        + "    displayId=0, name='app com.example/.Main'\n"
                        + "  FocusRequests:\n"
                        + "  Display: 0\n"
                        + "    Windows:\n"
                        + "      0: name=gesture Gesture Monitor, id=1, "
                        + "displayId=0, inputConfig=TRUSTED_OVERLAY, alpha=1, "
                        + "applicationInfo.name=, ownerPid=100, ownerUid=1000, "
                        + "token=x\n"
                        + "      1: name=app com.example/.Main, id=2, "
                        + "displayId=0, inputConfig=0x0, alpha=1, "
                        + "applicationInfo.name=ActivityRecord{123 u0 "
                        + "com.example/.Main t7}, ownerPid=200, "
                        + "ownerUid=10100, token=y\n";

        final TaskInputWindowParser.WindowSnapshot snapshot =
                TaskInputWindowParser.readWindowSnapshot(focusDump);

        assertTrue(snapshot.systemDialogs().isEmpty());
        assertEquals("application", snapshot.focusedWindow(0).kind);
    }

    @Test
    public void detectsVisibleNotificationShadeOnPhoneDisplay() {
        final String dump =
                "Input Dispatcher State:\n"
                        + "  Display: 0\n"
                        + "    Windows:\n"
                        + "      0: name=shade NotificationShade, id=1, "
                        + "displayId=0, inputConfig=TRUSTED_OVERLAY, alpha=1, "
                        + "applicationInfo.name=, ownerPid=100, "
                        + "ownerUid=10100, token=x\n"
                        + "      1: name=status StatusBar, id=2, "
                        + "displayId=0, inputConfig=TRUSTED_OVERLAY, alpha=1, "
                        + "applicationInfo.name=, ownerPid=100, "
                        + "ownerUid=10100, token=y\n";

        assertTrue(TaskInputWindowParser.hasVisibleNotificationPanel(dump, 0));
        assertFalse(TaskInputWindowParser.hasVisibleNotificationPanel(dump, 3));
    }

    @Test
    public void ignoresClosedNotificationShadeAndVisibleStatusBar() {
        final String dump =
                "Input Dispatcher State:\n"
                        + "  Display: 0\n"
                        + "    Windows:\n"
                        + "      0: name=shade NotificationShade, id=1, "
                        + "displayId=0, inputConfig=NOT_VISIBLE | "
                        + "TRUSTED_OVERLAY, alpha=1, applicationInfo.name=, "
                        + "ownerPid=100, ownerUid=10100, token=x\n"
                        + "      1: name=status StatusBar, id=2, "
                        + "displayId=0, inputConfig=TRUSTED_OVERLAY, alpha=1, "
                        + "applicationInfo.name=, ownerPid=100, "
                        + "ownerUid=10100, token=y\n";

        assertFalse(TaskInputWindowParser.hasVisibleNotificationPanel(dump, 0));
    }

    private static final String FOCUS = "Input Dispatcher State:\n"
            + "  FocusedApplications:\n"
            + "    displayId=20, name='ActivityRecord{1 u0 app/.Main t42}'\n"
            + "  FocusedWindows:\n"
            + "    displayId=20, name='abc app/.Main'\n"
            + "  FocusRequests:\n  Display: 20\n    Windows:\n";

    private static String inputRow(String title, String config, int task) {
        return "      0: name=abc " + title + ", id=1, displayId=20, inputConfig=" + config
                + ", alpha=1, applicationInfo.name=ActivityRecord{1 u0 app/.Main t" + task
                + "}, ownerPid=123, ownerUid=10100, token=x\n";
    }

    @Test
    public void onlyLiveRowCanOwnFocusedWindowRegardlessOfOrder() {
        final String live = inputRow("app/.Main", "0x0", 42);
        for (String config : new String[]{"CLONE", "NOT_VISIBLE"}) {
            final String other = inputRow("app/.Old", config, 99);
            for (String rows : new String[]{other + live, live + other}) {
                final String dump = FOCUS + rows;
                assertEquals(42, TaskInputWindowParser.readWindowSnapshot(dump).focusedWindow(20).taskId);
                assertEquals(42, TaskInputWindowParser.findFocusedTaskId(dump, 20));
                assertTrue(TaskInputWindowParser.isTaskFocused(dump, 20, 42));
                assertFalse(TaskInputWindowParser.isTaskFocused(dump, 20, 99));
            }
            final String onlyCopy = FOCUS + other;
            assertNull(TaskInputWindowParser.readWindowSnapshot(onlyCopy).focusedWindow(20));
            assertFalse(TaskInputWindowParser.isTaskFocused(onlyCopy, 20, 42));
            assertEquals(-1, TaskInputWindowParser.findFocusedTaskId(onlyCopy, 20));
            assertFalse(TaskInputWindowParser.hasVisibleNotificationPanel(
                    FOCUS + inputRow("NotificationShade", config, 99), 20));
        }
    }

    @Test
    public void truncatedSnapshotCannotConfirmAnyInputWindow() {
        final String dump = FOCUS + inputRow("NotificationShade", "0x0", 42) + DUMP
                + "[MagicDesk: command output truncated]";
        assertEquals(-1, TaskInputWindowParser.findFocusedTaskId(dump, 20));
        assertFalse(TaskInputWindowParser.isTaskFocused(dump, 20, 42));
        assertFalse(TaskInputWindowParser.hasVisibleNotificationPanel(dump, 20));
        assertNull(TaskInputWindowParser.findCaption(dump, 6362));
        assertNull(TaskInputWindowParser.findResize(dump, 6362));
        assertNull(TaskInputWindowParser.findMaximizeMenu(dump, 6362));
        assertTrue(TaskInputWindowParser.describeFocus(dump, 20).contains("truncated=true"));
    }

    @Test
    public void malformedDisplayCannotHideValidFocus() {
        final String dump = FOCUS.replace("    displayId=20, name='ActivityRecord",
                "    displayId=999999999999, name='ActivityRecord{0 u0 x/.Y t1}'\n"
                + "    displayId=20, name='ActivityRecord") + inputRow("app/.Main", "0x0", 42);
        assertTrue(TaskInputWindowParser.isTaskFocused(dump, 20, 42));
        assertEquals(42, TaskInputWindowParser.findFocusedTaskId(dump, 20));
    }

    @Test
    public void rejectsTruncatedWindowSnapshot() {
        final TaskInputWindowParser.WindowSnapshot snapshot =
                TaskInputWindowParser.readWindowSnapshot(
                        "Input Dispatcher State:\n"
                                + "  FocusedWindows:\n"
                                + "[MagicDesk: command output truncated]");

        assertFalse(snapshot.available);
    }

    private static final String FRAME_TITLE =
            BuildConfig.APPLICATION_ID + "/" + WindowFrameActivity.class.getName();

    /** A framed window's frame task 3493 and its application task 3457, as Android lists them. */
    private static final String FRAMED_DUMP =
            "Input Dispatcher State:\n"
                    + "  Display: 0\n"
                    + "    Windows:\n"
                    + "      11: name=54ff6cb com.example/com.example.Main, id=65076, "
                    + "displayId=0, inputConfig=0x0, alpha=1, frame=[847,1112][1520,2280], "
                    + "globalScale=1, applicationInfo.name=ActivityRecord{12106957 u0 "
                    + "com.example/com.example.Main t3457}, applicationInfo.token=0xb1, "
                    + "touchableRegion=[847,1112][1520,2280], ownerPid=16759, ownerUid=10274, "
                    + "dispatchingTimeout=5000ms, token=0xb2, touchOcclusionMode=BLOCK_UNTRUSTED\n"
                    + "      14: name=dfb91d0 MagicDesk window border, id=65075, displayId=0, "
                    + "inputConfig=NOT_FOCUSABLE, alpha=1, frame=[831,1096][847,2296], "
                    + "globalScale=1, applicationInfo.name=ActivityRecord{114620760 u0 "
                    + FRAME_TITLE + " t3493}, applicationInfo.token=0xb3, "
                    + "touchableRegion=[831,1096][847,2296], ownerPid=24293, ownerUid=10226, "
                    + "dispatchingTimeout=5000ms, token=0xb4, touchOcclusionMode=BLOCK_UNTRUSTED\n"
                    + "      17: name=8e6c0a0 " + FRAME_TITLE + ", id=65069, displayId=0, "
                    + "inputConfig=NOT_FOCUSABLE, alpha=1, frame=[1520,1096][1591,2296], "
                    + "globalScale=1, applicationInfo.name=ActivityRecord{114620760 u0 "
                    + FRAME_TITLE + " t3493}, applicationInfo.token=0xb3, "
                    + "touchableRegion=[1520,1096][1591,2296], ownerPid=24293, ownerUid=10226, "
                    + "dispatchingTimeout=5000ms, token=0xb5, touchOcclusionMode=BLOCK_UNTRUSTED\n"
                    + "      18: name=eb72ab1 ActivityRecordInputSink " + FRAME_TITLE + ", "
                    + "id=65080, displayId=0, inputConfig=NO_INPUT_CHANNEL | NOT_FOCUSABLE, "
                    + "alpha=1, frame=[1591,1096][1591,1096], globalScale=0, "
                    + "applicationInfo.name=, applicationInfo.token=<null>, "
                    + "touchableRegion=[831,1096][1591,2296], ownerPid=3249, ownerUid=1000, "
                    + "dispatchingTimeout=0ms, token=0x0, touchOcclusionMode=BLOCK_UNTRUSTED\n";

    @Test
    public void findsTheInputWindowsOfOneTaskWithTheirTitles() {
        final java.util.List<TaskInputWindowParser.Entry> frame =
                TaskInputWindowParser.findTaskWindows(FRAMED_DUMP, 3493);

        assertEquals(2, frame.size());
        assertEquals("MagicDesk window border", frame.get(0).title);
        assertEquals(831, frame.get(0).frame.left);
        assertEquals(2296, frame.get(0).frame.bottom);
        assertTrue(frame.get(0).hasConfig("NOT_FOCUSABLE"));
        assertTrue(frame.get(0).hasInputChannel());
        assertEquals(FRAME_TITLE, frame.get(1).title);
        assertEquals(1520, frame.get(1).frame.left);

        final java.util.List<TaskInputWindowParser.Entry> application =
                TaskInputWindowParser.findTaskWindows(FRAMED_DUMP, 3457);
        assertEquals(1, application.size());
        assertEquals("com.example/com.example.Main", application.get(0).title);
        assertTrue(TaskInputWindowParser.findTaskWindows(FRAMED_DUMP, 349).isEmpty());
    }

    /** ColorOS prints the whole input dump twice; each window is one window, not two. */
    @Test
    public void readsTheWindowsOfADumpPrintedTwiceOnce() {
        final String trailer = "  InputTracer: Disabled\n"
                + "\n"
                + "Current Java Log Level : 0\n"
                + "INPUT MANAGER (dumpsys input)\n"
                + "\n"
                + "Input properties:\n";

        final String framedTwice = FRAMED_DUMP + trailer + FRAMED_DUMP;
        assertEquals(2, TaskInputWindowParser.findTaskWindows(framedTwice, 3493).size());
        assertEquals(1, TaskInputWindowParser.findTaskWindows(framedTwice, 3457).size());

        final String twice = DUMP + trailer + DUMP.replace("frame=[340,240][1140,280]",
                "frame=[0,0][1,1]");
        assertEquals("[340,240][1140,280]",
                TaskInputWindowParser.findCaption(twice, 6362).frame.toString());
        final String state = TaskInputWindowParser.currentDispatcherState(twice);
        assertTrue(state.endsWith("  InputTracer: Disabled\n\n"));
        assertFalse(state.contains("Current Java Log Level"));
    }
}
