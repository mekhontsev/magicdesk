package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;

import android.os.Process;
import android.view.Display;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public final class ShellSystemDialogTrackerTest {
    @Test
    public void emitsOnlyConfiguredDisplayChanges() {
        final List<String> events = new ArrayList<>();
        final ShellSystemDialogTracker tracker =
                new ShellSystemDialogTracker(
                        new ShellSystemDialogPolicy(Set.of("android")),
                        (displayId, visible) ->
                                events.add(displayId + ":" + visible));

        tracker.configure(2, snapshot(2, "example.app", 10600));
        tracker.onInputWindowsChanged(snapshot(
                3, "android", Process.SYSTEM_UID));
        tracker.onInputWindowsChanged(snapshot(
                2, "android", Process.SYSTEM_UID));
        tracker.onInputWindowsChanged(snapshot(
                2, "android", Process.SYSTEM_UID));
        tracker.onInputWindowsChanged(snapshot(2, "example.app", 10600));

        assertEquals(java.util.Arrays.asList(
                "2:false", "2:true", "2:false"), events);
    }

    @Test
    public void clearingConfigurationReleasesVisibleHold() {
        final List<String> events = new ArrayList<>();
        final ShellSystemDialogTracker tracker =
                new ShellSystemDialogTracker(
                        new ShellSystemDialogPolicy(Set.of("android")),
                        (displayId, visible) ->
                                events.add(displayId + ":" + visible));

        tracker.configure(2, snapshot(2, "android", Process.SYSTEM_UID));
        tracker.configure(
                Display.INVALID_DISPLAY,
                FrameworkInputWindowState.Snapshot.unavailable());

        assertEquals(java.util.Arrays.asList("2:true", "2:false"), events);
    }

    @Test
    public void shadeTrackerFollowsTheKeyguardAndShadeOfItsDisplay() {
        final List<String> events = new ArrayList<>();
        final ShellSystemDialogTracker tracker = ShellSystemDialogTracker.systemShade(
                (displayId, visible) -> events.add(displayId + ":" + visible));

        tracker.configure(0, FrameworkInputWindowState.fromWindows(
                Collections.singletonList(shade(0))));
        tracker.onInputWindowsChanged(FrameworkInputWindowState.fromWindows(
                Collections.singletonList(shade(0))));
        tracker.onInputWindowsChanged(snapshot(0, "example.app", 10600));
        tracker.onInputWindowsChanged(FrameworkInputWindowState.fromWindows(
                Collections.singletonList(shade(3))));
        // A focused system dialog is not the shade.
        tracker.onInputWindowsChanged(snapshot(0, "com.android.systemui", 10206));
        tracker.onInputWindowsChanged(FrameworkInputWindowState.fromWindows(
                Collections.singletonList(shade(0))));
        tracker.onInputWindowsChanged(FrameworkInputWindowState.Snapshot.unavailable());

        assertEquals(java.util.Arrays.asList(
                "0:true", "0:false", "0:true", "0:false"), events);
    }

    private static FrameworkInputWindowState.Window shade(final int displayId) {
        return new FrameworkInputWindowState.Window(displayId, "com.android.systemui",
                "NotificationShade", 10206, 0, FrameworkInputWindowState.TYPE_NOTIFICATION_SHADE);
    }

    private static FrameworkInputWindowState.Snapshot snapshot(
            final int displayId,
            final String packageName,
            final int ownerUid) {
        return FrameworkInputWindowState.fromWindows(Collections.singletonList(
                new FrameworkInputWindowState.Window(
                        displayId, packageName, packageName, ownerUid, 0, 2)));
    }
}
