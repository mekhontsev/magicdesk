package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class DesktopSelfTestPhoneUiObserverTest {
    @Test
    public void waitsForRestoredVisibilityWithoutOpeningOrRepairingTheTouchpad()
            throws Exception {
        RuntimeSourceFixture.verify("""
                static boolean requested, visible, reveal, interrupt;
                static long now;
                static int waits;
                static class SystemClock { static long uptimeMillis() { return now; } }
                static class PhoneTouchpadController {
                    static boolean shouldRemainVisible(int display) { return requested; }
                }
                static class MagicDeskTouchpadActivity {
                    static boolean isVisible(int display) { return visible; }
                }
                static class DesktopAutomationEventJournal {
                    static long latestId() { return 10; }
                    static long awaitChange(long event, long remaining) throws InterruptedException {
                        waits++;
                        check(remaining > 0, "invalid event timeout");
                        if (interrupt) throw new InterruptedException();
                        if (reveal) { visible = true; now++; }
                        else now += remaining;
                        return event + 1;
                    }
                }
                public static void verify() throws Exception {
                    awaitTouchpadRestored(7, 500);
                    check(waits == 0, "waited without a touchpad request");
                    requested = true; visible = true;
                    awaitTouchpadRestored(7, 500);
                    check(waits == 0, "waited after visibility was committed");
                    visible = false; reveal = true;
                    awaitTouchpadRestored(7, 500);
                    check(waits == 1 && visible, "did not observe lifecycle event");
                    visible = false; reveal = false;
                    try {
                        awaitTouchpadRestored(7, 500);
                        throw new AssertionError("missing touchpad passed");
                    } catch (IOException expected) { }
                    interrupt = true;
                    try {
                        awaitTouchpadRestored(7, 500);
                        throw new AssertionError("interrupted wait passed");
                    } catch (IOException expected) {
                        check(Thread.interrupted(), "lost interruption");
                    }
                }
                """ + RuntimeSourceFixture.methods("DesktopSelfTestPhoneUiObserver",
                        "awaitTouchpadRestored"));
    }

    @Test public void bothTaskSourcesObserveTheSamePhoneAndRequestedTouchpad() throws Exception {
        RuntimeSourceFixture.verify("static " + RuntimeSourceFixture.nestedClass(
                "DesktopSelfTestPhoneUiObserver", "DesktopSelfTestPhoneUiObserver") + """
                static class SystemClock { static long uptimeMillis() { return 42; } }
                static class Display { static final int DEFAULT_DISPLAY = 0, INVALID_DISPLAY = -1; }
                static class DesktopAutomationEventJournal {
                    static long latestId() { return 0; }
                    static long awaitChange(long id, long wait) throws InterruptedException { return id; }
                }
                static class DesktopSelfTestGuardWindow { static boolean isVisible() { return false; } }
                static class DesktopChromeActivity {}
                static class DesktopSelfTestComponents {
                    static boolean isFixtureComponent(String s) { return "fixture".equals(s); }
                }
                static boolean hasClass(String component, String type) { return type.equals(component); }
                static class TaskRepository {
                    static class TaskEntry {
                        int displayId, taskId; String componentName, topActivityName, windowingMode;
                        boolean visible = true;
                    }
                }
                static class TaskStackParser { static class Entry extends TaskRepository.TaskEntry {} }
                static class DesktopSelfTestTasks {
                    static List<TaskStackParser.Entry> tasks = new ArrayList<>();
                    static List<TaskStackParser.Entry> readStack() { return tasks; }
                }
                static class MagicDeskTouchpadActivity {
                    static int requestedTaskId(int display) { return display == 7 ? 9 : -1; }
                    static boolean isVisible(int display) { return display == 8; }
                }
                static class PhoneTouchpadController {
                    static boolean isSupported(int display) { return display == 7; }
                    static boolean shouldRemainVisible(int display) { return display == 7; }
                    static boolean isVisible() { return MagicDeskTouchpadActivity.isVisible(8); }
                }
                static DesktopSelfTestPhoneUiObserver.Observation sample(boolean full,
                        TaskStackParser.Entry... tasks) throws Exception {
                    DesktopSelfTestPhoneUiObserver.begin(7);
                    DesktopSelfTestTasks.tasks = List.of(tasks);
                    if (full) DesktopSelfTestPhoneUiObserver.sampleCurrentTasks();
                    else DesktopSelfTestPhoneUiObserver.observePhoneTasks(List.of(tasks));
                    return DesktopSelfTestPhoneUiObserver.finish(7);
                }
                public static void verify() throws Exception {
                    var fixture = new TaskStackParser.Entry(); fixture.topActivityName = "fixture";
                    var pad = new TaskStackParser.Entry(); pad.taskId = 9;
                    pad.topActivityName = "io.github.mekhontsev.magicdesk.MagicDeskTouchpadActivity";
                    for (boolean full : new boolean[] { false, true }) {
                        fixture.displayId = 0;
                        check(sample(full, fixture).fixtureExposed, "missed top fixture: " + full);
                        fixture.displayId = 7;
                        check(!sample(full, fixture).fixtureExposed, "counted external fixture");
                        fixture.displayId = 0;
                        pad.taskId = 9;
                        var matching = sample(full, pad, fixture);
                        check(matching.touchpadSeen && !matching.fixtureExposed, "missed phone touchpad");
                        pad.taskId = 10;
                        var unrelated = sample(full, pad, fixture);
                        check(!unrelated.touchpadSeen && !unrelated.touchpadVisibleAtFinish,
                                "another target's touchpad counted");
                    }
                    fixture.taskId = 42;
                    DesktopSelfTestPhoneUiObserver.begin(7);
                    DesktopSelfTestPhoneUiObserver.expectPhoneFixture(42);
                    DesktopSelfTestPhoneUiObserver.observePhoneTasks(List.of(fixture));
                    check(!DesktopSelfTestPhoneUiObserver.finish(7).fixtureExposed,
                            "intentional transfer counted as accidental exposure");
                    DesktopSelfTestPhoneUiObserver.begin(7);
                    DesktopSelfTestPhoneUiObserver.expectPhoneFixture(42);
                    DesktopSelfTestPhoneUiObserver.expectPhoneFixture(-1);
                    DesktopSelfTestPhoneUiObserver.observePhoneTasks(List.of(fixture));
                    check(DesktopSelfTestPhoneUiObserver.finish(7).fixtureExposed,
                            "transfer allowance survived round trip");
                    var chrome = new TaskStackParser.Entry();
                    chrome.taskId = 12;
                    chrome.componentName = DesktopChromeActivity.class.getName();
                    for (int display : new int[]{0, 7}) {
                        DesktopSelfTestPhoneUiObserver.begin(display);
                        chrome.windowingMode = "fullscreen";
                        DesktopSelfTestPhoneUiObserver.observePhoneTasks(List.of(chrome));
                        chrome.windowingMode = "6";
                        DesktopSelfTestPhoneUiObserver.observePhoneTasks(List.of(chrome));
                        chrome.windowingMode = "multi-window";
                        DesktopSelfTestTasks.tasks = List.of(chrome);
                        DesktopSelfTestPhoneUiObserver.sampleCurrentTasks();
                        check(DesktopSelfTestPhoneUiObserver.finish(display).phoneTaskModeChanged == (display == 7),
                                "only the selected display owns chrome");
                    }
                }
                """);
    }

    @Test
    public void rejectsOnlyUnexpectedFreeformTasksAfterTheBaseline() {
        final DesktopSelfTestPhoneUiObserver.PhoneTaskModeGuard guard =
                new DesktopSelfTestPhoneUiObserver.PhoneTaskModeGuard();

        assertNull(guard.observe(1, "freeform", false));
        guard.completeBaseline();
        assertNull(guard.observe(2, "fullscreen", false));
        assertFalse(guard.violated());

        guard.observe(3, "freeform", false);
        assertTrue(guard.violated());
    }

    @Test public void desktopChromeCannotBecomeAnExtraFloatingWindow() {
        var guard = new DesktopSelfTestPhoneUiObserver.PhoneTaskModeGuard();
        guard.completeBaseline();
        guard.observe(3, "freeform", true);
        assertTrue(guard.violated());
    }

    @Test
    public void rejectsAWindowingModeChangeAfterTheBaseline() {
        final DesktopSelfTestPhoneUiObserver.PhoneTaskModeGuard guard =
                new DesktopSelfTestPhoneUiObserver.PhoneTaskModeGuard();

        guard.observe(1, "fullscreen", false);
        guard.completeBaseline();
        guard.observe(1, "freeform", false);

        assertTrue(guard.violated());
    }

    @Test
    public void requiresTheRequestedTouchpadToBeRestored() {
        assertTrue(observation(
                true, true, true, false, false).touchpadStable());
        assertFalse(observation(
                false, true, true, false, false).touchpadStable());
        assertFalse(observation(
                true, false, true, false, false).touchpadStable());
        assertTrue(observation(
                true, true, true, true, false).touchpadStable());
        assertFalse(observation(
                true, true, false, false, true).touchpadStable());
        assertTrue(observation(
                true, true, true, false, true).touchpadStable());
    }

    private static DesktopSelfTestPhoneUiObserver.Observation observation(
            final boolean requested,
            final boolean seen,
            final boolean visible,
            final boolean stopped,
            final boolean missing) {
        return new DesktopSelfTestPhoneUiObserver.Observation(
                true,
                true,
                requested,
                seen,
                visible,
                stopped,
                missing,
                false,
                false,
                "test");
    }
}
