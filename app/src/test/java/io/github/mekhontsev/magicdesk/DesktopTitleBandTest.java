package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;

import org.junit.Test;

/** Which window the title strip titles; windows are listed topmost first, as snapshots are. */
public final class DesktopTitleBandTest {
    private static ShellTaskCatalog.Window window(long id, boolean active, boolean maximized,
            boolean fullscreen, boolean minimized) {
        return window(id, active, maximized, fullscreen, minimized, false);
    }

    private static ShellTaskCatalog.Window window(long id, boolean active, boolean maximized,
            boolean fullscreen, boolean minimized, boolean captionless) {
        return new ShellTaskCatalog.Window(id, new ShellTaskCatalog.Task((int) id, "0:app:" + id, "Window " + id,
                "app", active, fullscreen, maximized, minimized, captionless));
    }

    @Test public void titlesTheTopmostMaximizedWindowActiveOrNot() {
        var behind = window(1, false, true, false, false);
        var active = window(2, true, true, false, false);
        assertEquals(active, DesktopTitleBand.target(List.of(active, behind)));
        // A focused window floating above a maximized one leaves it the strip, inactive.
        assertEquals(behind, DesktopTitleBand.target(List.of(window(3, true, false, false, false), behind)));
        // An open Desktop menu holds focus, so no window is active.
        assertEquals(behind, DesktopTitleBand.target(List.of(behind)));
        var top = window(2, false, true, false, false);
        assertEquals(top, DesktopTitleBand.target(List.of(top, behind)));
        assertNull(DesktopTitleBand.target(List.of(window(3, true, false, false, false))));
        assertNull(DesktopTitleBand.target(List.of()));
    }

    @Test public void aFullscreenWindowAboveCoversTheStrip() {
        var behind = window(1, false, true, false, false);
        assertNull(DesktopTitleBand.target(List.of(window(2, true, false, true, false), behind)));
        assertNull(DesktopTitleBand.target(List.of(window(2, true, true, true, false))));
        // One below the maximized window does not.
        assertEquals(behind, DesktopTitleBand.target(List.of(behind, window(2, false, false, true, false))));
    }

    @Test public void minimizedWindowsArePassedOver() {
        var behind = window(1, false, true, false, false);
        assertEquals(behind, DesktopTitleBand.target(List.of(window(2, false, true, false, true), behind)));
        assertEquals(behind, DesktopTitleBand.target(List.of(window(2, false, false, true, true), behind)));
        assertNull(DesktopTitleBand.target(List.of(window(1, true, true, false, true))));
    }

    @Test public void captionlessWindowKeepsItsTitleBandWhileInactive() {
        // The strip carries a captionless window's only controls, so they stay reachable.
        var captionless = window(2, true, true, false, false, true);
        assertEquals(captionless, DesktopTitleBand.target(List.of(captionless)));
        var unfocused = window(2, false, true, false, false, true);
        assertEquals(unfocused, DesktopTitleBand.target(List.of(window(3, true, false, false, false), unfocused)));
        assertNull(DesktopTitleBand.target(List.of(window(2, false, true, false, true, true))));
    }
}
