package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.os.Process;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public final class FrameworkInputWindowStateTest {
    @Test
    public void topFocusableSystemWindowIsTransientLayer() {
        final FrameworkInputWindowState.Snapshot snapshot =
                FrameworkInputWindowState.fromWindows(Arrays.asList(
                        window(2, "taskbar", 10647, 4),
                        window(2, "android", Process.SYSTEM_UID, 0),
                        window(2, "example.app", 10600, 0)));

        assertTrue(snapshot.available);
        assertEquals("android", snapshot.focusedWindow(2).packageName);
    }

    @Test
    public void focusedApplicationIsNotSystemLayer() {
        final FrameworkInputWindowState.Snapshot snapshot =
                FrameworkInputWindowState.fromWindows(Collections.singletonList(
                        window(2, "example.app", 10600, 0)));

        assertEquals("example.app", snapshot.focusedWindow(2).packageName);
    }

    @Test
    public void invisibleAndClonedWindowsCannotOwnFocus() {
        final FrameworkInputWindowState.Snapshot snapshot =
                FrameworkInputWindowState.fromWindows(Arrays.asList(
                        window(2, "android", Process.SYSTEM_UID, 2),
                        window(2, "android", Process.SYSTEM_UID, 65_536),
                        window(2, "example.app", 10600, 0)));

        assertEquals("example.app", snapshot.focusedWindow(2).packageName);
    }

    @Test
    public void shownNotificationShadeCoversOnlyItsDisplay() {
        final FrameworkInputWindowState.Window shade = new FrameworkInputWindowState.Window(
                0, "com.android.systemui", "NotificationShade", 10206, 0,
                FrameworkInputWindowState.TYPE_NOTIFICATION_SHADE);
        final FrameworkInputWindowState.Snapshot snapshot =
                FrameworkInputWindowState.fromWindows(Arrays.asList(
                        shade, window(0, "example.app", 10600, 0)));

        assertTrue(snapshot.systemShadeShown(0));
        assertFalse(snapshot.systemShadeShown(2));
        // The shade also owns focus when it accepts input.
        assertEquals("com.android.systemui", snapshot.focusedWindow(0).packageName);
    }

    @Test
    public void hiddenOrClonedShadeAndOtherSystemUiWindowsAreNotTheShade() {
        final FrameworkInputWindowState.Snapshot snapshot =
                FrameworkInputWindowState.fromWindows(Arrays.asList(
                        new FrameworkInputWindowState.Window(0, "com.android.systemui",
                                "NotificationShade", 10206, 2,
                                FrameworkInputWindowState.TYPE_NOTIFICATION_SHADE),
                        new FrameworkInputWindowState.Window(1, "com.android.systemui",
                                "NotificationShade", 10206, 65_536,
                                FrameworkInputWindowState.TYPE_NOTIFICATION_SHADE),
                        // The status bar itself stays shown; it is not the shade.
                        new FrameworkInputWindowState.Window(0, "com.android.systemui",
                                "StatusBar", 10206, 4, 2000)));

        assertFalse(snapshot.systemShadeShown(0));
        assertFalse(snapshot.systemShadeShown(1));
        assertFalse(FrameworkInputWindowState.Snapshot.unavailable().systemShadeShown(0));
    }

    @Test
    public void unavailableSnapshotDoesNotReportSystemLayer() {
        final FrameworkInputWindowState.Snapshot snapshot =
                FrameworkInputWindowState.fromWindows(null);

        assertFalse(snapshot.available);
        assertNull(snapshot.focusedWindow(2));
    }

    private static FrameworkInputWindowState.Window window(
            final int displayId,
            final String packageName,
            final int ownerUid,
            final int inputConfig) {
        return new FrameworkInputWindowState.Window(
                displayId, packageName, packageName, ownerUid, inputConfig, 2);
    }
}
