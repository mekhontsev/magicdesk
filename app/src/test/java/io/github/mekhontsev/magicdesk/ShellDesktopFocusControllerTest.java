package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;

import org.junit.Test;

import java.util.Arrays;

public final class ShellDesktopFocusControllerTest {
    @Test public void interruptedCloseStillDrainsWorkAndSealsAdmission() throws Exception {
        var controller = new ShellDesktopFocusController(null, () -> false, null, null);
        var field = ShellDesktopFocusController.class.getDeclaredField("mExecutor");
        field.setAccessible(true);
        var worker = (java.util.concurrent.ExecutorService) field.get(controller);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var time = java.util.concurrent.TimeUnit.SECONDS;
        var earlier = worker.submit(() -> { entered.countDown(); release.await(); return true; });
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            assertTrue(entered.await(3, time));
            var closing = pool.submit(() -> {
                Thread.currentThread().interrupt();
                controller.close();
                return Thread.currentThread().isInterrupted();
            });
            try { closing.get(200, java.util.concurrent.TimeUnit.MILLISECONDS); org.junit.Assert.fail("closed before drain"); }
            catch (java.util.concurrent.TimeoutException expected) {}
            release.countDown();
            assertTrue(earlier.get(3,time));
            assertTrue(closing.get(3,time));
            controller.close();
            org.junit.Assert.assertThrows(IllegalStateException.class, () -> controller.configure(4));
        } finally { release.countDown(); pool.shutdownNow(); controller.close(); }
    }

    @Test
    public void launchSupersedesRepairFromStartDismissal() {
        final ShellDesktopFocusController.FocusObservation focus =
                new ShellDesktopFocusController.FocusObservation();
        final long editor = focus.observed(41);
        focus.beginTransfer();
        assertFalse(focus.isCurrent(41, editor));
        final long launching = focus.observed(42);
        assertFalse(focus.isCurrent(42, launching));
        focus.endTransfer();
        assertFalse(focus.isCurrent(41, editor));
        assertFalse(focus.isCurrent(42, launching));
        final long committed = focus.observed(42);
        assertTrue(focus.isCurrent(42, committed));
    }

    @Test
    public void lossAndReactivationDoNotReviveAnOldRepair() {
        final ShellDesktopFocusController.FocusObservation focus =
                new ShellDesktopFocusController.FocusObservation();
        final long first = focus.observed(41);
        focus.lost(41);
        assertFalse(focus.isCurrent(41, first));
        final long second = focus.observed(41);
        assertFalse(focus.isCurrent(41, first));
        assertTrue(focus.isCurrent(41, second));
        focus.lost(42);
        assertTrue(focus.isCurrent(41, second));
    }

    @Test
    public void replacementAndInfrastructureCancelPendingConfirmation() {
        final ShellDesktopFocusController.FocusObservation focus =
                new ShellDesktopFocusController.FocusObservation();
        final long first = focus.observed(41);
        final long second = focus.observed(42);
        assertFalse(focus.isCurrent(41, first));
        assertTrue(focus.isCurrent(42, second));
        focus.clear();
        assertFalse(focus.isCurrent(42, second));
    }

    @Test
    public void overlappingTransfersCannotReleaseEachOthersFence() {
        final ShellDesktopFocusController.FocusObservation focus =
                new ShellDesktopFocusController.FocusObservation();
        focus.beginTransfer();
        focus.beginTransfer();
        focus.endTransfer();
        final long intermediate = focus.observed(42);
        assertFalse(focus.isCurrent(42, intermediate));
        focus.endTransfer();
        assertFalse(focus.isCurrent(42, intermediate));
        final long current = focus.observed(42);
        assertTrue(focus.isCurrent(42, current));
    }

    @Test
    public void homeTargetUsesImmediateFocusRepairPath() {
        assertTrue(ShellDesktopFocusController.isDesktopHostTarget(
                1, BuildConfig.APPLICATION_ID, DesktopHostComponents.INDEPENDENT_CLASS));
        assertFalse(ShellDesktopFocusController.isDesktopHostTarget(
                2, BuildConfig.APPLICATION_ID, DesktopHostComponents.INDEPENDENT_CLASS));
        assertFalse(ShellDesktopFocusController.isDesktopHostTarget(
                0, BuildConfig.APPLICATION_ID, "unknown"));
        assertTrue(ShellDesktopFocusController.isDesktopHostTarget(
                2,
                BuildConfig.APPLICATION_ID,
                BuildConfig.APPLICATION_ID + ".DesktopActivity"));
        assertTrue(ShellDesktopFocusController.isDesktopHostTarget(
                2,
                BuildConfig.APPLICATION_ID,
                BuildConfig.APPLICATION_ID + ".PhoneHomeActivity"));
        assertFalse(ShellDesktopFocusController.isDesktopHostTarget(
                1,
                BuildConfig.APPLICATION_ID,
                BuildConfig.APPLICATION_ID + ".DesktopActivity"));
        assertFalse(ShellDesktopFocusController.isDesktopHostTarget(
                2,
                "example.launcher",
                "example.launcher.Home"));
    }

    @Test
    public void refreshesMissingOrStaleLiveInputFocus() throws Exception {
        assertTrue(requiresRefresh(
                50, 50, 42, -1, false));
        assertTrue(requiresRefresh(
                50, 50, 42, 41, true));
    }

    @Test
    public void ignoresCurrentOrDeadInputFocus() throws Exception {
        assertFalse(requiresRefresh(
                50, 50, 42, 42, true));
        assertFalse(requiresRefresh(
                50, 50, 42, 41, false));
    }

    @Test
    public void phoneNavigationIsNotMissingDesktopInput() throws Exception {
        assertFalse(requiresRefresh(
                50, 0, 42, -1, false));
        assertFalse(requiresRefresh(
                50, 0, 42, 41, true));
        assertFalse(requiresRefresh(
                50, -1, 42, -1, false));
        assertFalse(requiresRefresh(
                -1, -1, 42, -1, false));
    }

    @Test
    public void repairsOnlyTheActiveDisplayOnEveryTarget() throws Exception {
        assertTrue(requiresRefresh(
                0, 0, 42, -1, false));
        assertFalse(requiresRefresh(
                0, 50, 42, -1, false));
        assertFalse(requiresRefresh(
                50, 51, 42, -1, false));
    }

    private static boolean requiresRefresh(int display, int active, int target, int input, boolean live)
            throws ReflectiveOperationException {
        String dump = "Input Dispatcher State:\n  FocusedDisplayId: " + active + "\n"
                + "  FocusedApplications:\n  FocusedWindows:\n";
        if (input >= 0) dump += "    displayId=" + display + ", name='app com.test/.Main'\n";
        dump += "  FocusRequests:\n";
        if (input >= 0) dump += "    1: name=app com.test/.Main, id=1, displayId=" + display
                + ", inputConfig=0x0, alpha=1, applicationInfo.name=ActivityRecord{1 u0 com.test/.Main t"
                + input + "}, ownerUid=10001, token=x\n";
        return ShellDesktopFocusController.requiresInputFocusRefresh(
                TaskInputWindowParser.readWindowSnapshot(dump), display, target, id -> id == input && live);
    }

    @Test
    public void modalFocusIsNotAMissingInputWindow() throws Exception {
        String dump = "Input Dispatcher State:\n  FocusedDisplayId: 20\n  FocusedApplications:\n"
                + "    displayId=20, name='ActivityRecord{1 u0 app/.Main t42}'\n  FocusedWindows:\n"
                + "    displayId=20, name='abc Application Error: app'\n  FocusRequests:\n";
        assertFalse(ShellDesktopFocusController.requiresInputFocusRefresh(
                TaskInputWindowParser.readWindowSnapshot(dump), 20, 42,
                id -> { throw new AssertionError("dialog must not trigger a task lookup"); }));
    }

    @Test
    public void missingFreeformWindowRepairsItsRootButFullscreenKeepsPlane() {
        assertTrue(ShellDesktopFocusController
                .requiresParentReorderForMissingWindow(
                        FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM));
        // A captionless maximized window is a standalone root as well.
        assertTrue(ShellDesktopFocusController
                .requiresParentReorderForMissingWindow(
                        FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW));
        assertFalse(ShellDesktopFocusController
                .requiresParentReorderForMissingWindow(
                        FrameworkTaskSnapshot.WINDOWING_MODE_FULLSCREEN));
    }

    @Test
    public void confirmsVisibleOrganizerChildWithoutAssumingPlaneOrder() {
        final FrameworkTaskSnapshot front = snapshot(42, true, false);
        final FrameworkTaskSnapshot covered = snapshot(41, true, false);
        final FrameworkTaskSnapshot phoneHome = snapshot(
                43,
                FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME,
                BuildConfig.APPLICATION_ID + "/.PhoneHomeActivity",
                true,
                true);

        assertTrue(ShellDesktopFocusController.isFocusConfirmationReady(
                42, Arrays.asList(front, covered)));
        assertTrue(ShellDesktopFocusController.isFocusConfirmationReady(
                41, Arrays.asList(front, covered)));
        assertFalse(ShellDesktopFocusController.isFocusConfirmationReady(
                40, Arrays.asList(front, covered)));
        assertFalse(ShellDesktopFocusController.isFocusConfirmationReady(
                41, Arrays.asList(front, snapshot(41, false, true))));
        assertTrue(ShellDesktopFocusController.isFocusConfirmationReady(
                43, Arrays.asList(front, phoneHome)));
        final FrameworkTaskSnapshot panelHost = snapshot(
                44,
                1,
                BuildConfig.APPLICATION_ID + "/.DesktopChromeActivity",
                true,
                true);
        assertFalse(ShellDesktopFocusController.isFocusConfirmationReady(
                44, Arrays.asList(front, panelHost)));
    }

    private static FrameworkTaskSnapshot snapshot(
            final int taskId,
            final boolean visible,
            final boolean focused) {
        return snapshot(taskId, 1, "example/.Window", visible, focused);
    }

    private static FrameworkTaskSnapshot snapshot(
            final int taskId,
            final int activityType,
            final String componentName,
            final boolean visible,
            final boolean focused) {
        final String packageName = componentName.substring(
                0, componentName.indexOf('/'));
        return new FrameworkTaskSnapshot(
                new Object(),
                taskId,
                taskId,
                4,
                0,
                FrameworkTaskSnapshot.WINDOWING_MODE_FULLSCREEN,
                activityType,
                null,
                null,
                componentName,
                componentName,
                packageName,
                packageName,
                10000,
                packageName,
                new Rect(0, 0, 100, 100),
                visible,
                focused,
                null);
    }
}
