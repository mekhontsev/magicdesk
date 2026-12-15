package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.junit.Test;

public final class DisplayConnectionActionTest {
    private static DesktopDisplayInfo display(int id, String key, String transport) {
        return new DesktopDisplayInfo(id, key, "Screen", "Screen", transport, 1920, 1080, 200,
                true, false, "virtual".equals(transport), true);
    }

    @Test public void resumeNeedsTheSameExternalOutputAndALiveOwnedSource() {
        var parking = new ParkedOutputs();
        var a = display(1, "hdmi", "wired");
        var b = display(2, "cast", "wireless");
        var workspace = display(3, "one", "virtual");
        var spare = display(4, "two", "virtual");
        parking.presented(workspace, a);
        parking.presented(spare, b);
        assertSame(workspace, parking.previous(display(8, "hdmi", "wired")));
        assertNull(parking.previous(display(1, "projector", "wired")));
        assertNull(parking.previous(display(1, "hdmi", "wireless")));
        parking.removed(a.id);
        assertSame(workspace, parking.previous(a));
        parking.presented(workspace, b);
        assertNull(parking.previous(a));
        assertSame(workspace, parking.previous(b));
        parking.removed(workspace.id);
        assertNull(parking.previous(b));
        parking.presented(spare, a);
        parking.presented(display(0, "internal", "phone"), a);
        assertNull(parking.previous(a));
    }

    @Test public void noAutomaticWorkOnOtherTransportsOrUnknownIdentities() {
        for (String transport : new String[]{"virtual", "internal", "phone", "overlay", "unknown"})
            assertFalse(display(1, "id", transport).externalOutput());
        assertFalse(display(0, "hdmi", "wired").externalOutput());
        assertFalse(display(4, "", "wired").externalOutput());
        assertFalse(display(4, null, "wireless").externalOutput());
        assertTrue(new DesktopDisplayInfo(8, "untrusted", "HDMI", "HDMI", "wired", 1920, 1080, 200,
                false, true, false, false).externalOutput());
        assertFalse(new DesktopDisplayInfo(8, "private", "HDMI", "HDMI", "wired", 1920, 1080, 200,
                false, false, false, false).externalOutput());
    }

    @Test public void movingToAnotherOutputInvalidatesThePreviousResumePoint() {
        var parking = new ParkedOutputs();
        var source = display(4, "desk", "virtual");
        var hdmi = display(2, "hdmi", "wired");
        parking.presented(source, hdmi);
        parking.presented(source, display(0, "phone", "phone"));
        assertNull(parking.previous(hdmi));
        parking.presented(new DesktopDisplayInfo(4, "other", "Other", "Other", "virtual",
                1920, 1080, 200, true, false, false, false), hdmi);
        assertNull(parking.previous(hdmi));
    }

    @Test public void actionStoresIdentityRatherThanACommandOrDestination() throws Exception {
        assertSame(DisplayConnectionAction.Choice.NONE, DisplayConnectionAction.decode(""));
        for (var option : DisplayConnectionAction.Choice.values()) roundTrip(option);
        var app = AppReference.forTarget(new AppIdentity(10, "example.app"), AppLaunchTarget.packageDefault("example.app"));
        roundTrip(new DisplayConnectionAction.AndroidApp("Editor", app));
        var target = new LauncherTarget("termux", "/usr/apps/test.desktop", "com.termux", 10400, -1, 0);
        roundTrip(new DisplayConnectionAction.LinuxApp("Plasma", target, "f".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> new DisplayConnectionAction.LinuxApp("X", target, ""));
        assertThrows(IllegalArgumentException.class, () -> new DisplayConnectionAction.LinuxApp("X",
                new LauncherTarget("environment", "/linux", "", -1, 2000, 0), "0".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> DisplayConnectionAction.decode("OTHER"));
    }

    @Test public void unattendedLaunchApprovesExecutionNotTheLabelOrFileNameAlone() throws Exception {
        var target = new LauncherTarget("termux", "/usr/apps/test.desktop", "com.termux", 10400, -1, 0);
        var original = graphical("Editor", "editor %F");
        var selected = new DisplayConnectionAction.LinuxApp("Editor", target,
                ApplicationRecipeKey.of(original, target.path(), target.termuxPackage()));
        var saved = (DisplayConnectionAction.LinuxApp) DisplayConnectionAction.decode(
                DisplayConnectionAction.encode(selected));
        assertTrue(saved.accepts(graphical("Editor 2", "editor %F")));
        assertFalse(saved.accepts(graphical("Editor", "another-program %F")));
        assertFalse(saved.accepts(original.withGraphics(new GraphicalLaunchOptions(true, ""))));
        LauncherEntries.Lookup manual = () -> target;
        assertTrue(manual.accepts(graphical("Editor", "another-program %F")));
    }

    private static DesktopApplicationShortcut graphical(String name, String command) {
        return new DesktopApplicationShortcut(name, "editor", command, null, "", DesktopLaunchMode.AUTO,
                false, DesktopExecBackend.TERMUX, false).withGraphics(new GraphicalLaunchOptions(false, ""));
    }

    private static void roundTrip(DisplayConnectionAction action) throws Exception {
        String stored = DisplayConnectionAction.encode(action);
        assertFalse(stored.contains("exec"));
        assertFalse(stored.contains("displayId"));
        assertEquals(action, DisplayConnectionAction.decode(stored));
    }
}
