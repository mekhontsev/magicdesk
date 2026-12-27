package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import static org.junit.Assert.*;

public final class HostedApplicationLifetimeTest {
    @Test public void rootOutputDoesNotRequireAnApplicationWindow() {
        var lifetime = new HostedApplicationLifetime(HostedApplicationLifetime.Owner.ROOT_DESKTOP);
        lifetime.windows(false, false);
        assertFalse(lifetime.shouldClose());
        lifetime.completeLaunch("");
        assertTrue(lifetime.shouldClose());
    }

    @Test public void desktopLogoutRequiresBothCommandCompletionAndNoClients() {
        for (boolean commandFirst : new boolean[]{true, false}) {
            var lifetime = new HostedApplicationLifetime(HostedApplicationLifetime.Owner.ROOT_DESKTOP);
            lifetime.windows(true, true);
            if (commandFirst) lifetime.completeLaunch("");
            else lifetime.windows(false, false);
            assertFalse(lifetime.shouldClose());
            if (commandFirst) lifetime.windows(false, false);
            else lifetime.completeLaunch("");
            assertTrue(lifetime.shouldClose());
        }
    }

    @Test public void lastIconDoesNotShutDownAnExplicitServer() {
        for (var owner : HostedApplicationLifetime.Owner.values()) {
            var lifetime = new HostedApplicationLifetime(owner);
            lifetime.icons(true);
            lifetime.completeLaunch("");
            assertFalse(lifetime.shouldClose());
            lifetime.icons(false);
            assertEquals(owner != HostedApplicationLifetime.Owner.MANAGER, lifetime.shouldClose());
        }
    }

    @Test public void destroyingLastWindowDoesNotCancelCommandCleanup() {
        var lifetime = new HostedApplicationLifetime(HostedApplicationLifetime.Owner.CLIENT);
        lifetime.windows(true, true);
        lifetime.windows(false, false);
        assertFalse(lifetime.shouldClose());
        lifetime.completeLaunch("");
        assertTrue(lifetime.shouldClose());
    }

    @Test public void detachedLauncherDoesNotOwnRemainingWindows() {
        var lifetime = new HostedApplicationLifetime(HostedApplicationLifetime.Owner.CLIENT);
        lifetime.completeLaunch("");
        assertFalse(lifetime.shouldClose());
        lifetime.windows(true, true);
        assertFalse(lifetime.shouldClose());
        lifetime.windows(false, false);
        assertTrue(lifetime.shouldClose());
    }

    @Test public void startupGapCanBeFollowedByAnotherWindow() {
        var lifetime = new HostedApplicationLifetime(HostedApplicationLifetime.Owner.CLIENT);
        lifetime.windows(true, true);
        lifetime.windows(false, false);
        assertFalse(lifetime.shouldClose());
        lifetime.windows(true, true);
        lifetime.completeLaunch("");
        assertFalse(lifetime.shouldClose());
        assertTrue(lifetime.hadWindows());
        assertTrue(lifetime.launchFinished());
    }

    @Test public void unmappedWindowStillRetainsSession() {
        var lifetime = new HostedApplicationLifetime(HostedApplicationLifetime.Owner.CLIENT);
        lifetime.windows(true, true);
        lifetime.completeLaunch("");
        lifetime.windows(true, false);
        assertFalse(lifetime.shouldClose());
    }

    @Test public void trayIconsKeepAnApplicationWithoutWindowsPresent() {
        var lifetime = new HostedApplicationLifetime(HostedApplicationLifetime.Owner.CLIENT);
        lifetime.windows(true, true);
        lifetime.icons(true);
        lifetime.completeLaunch("");
        lifetime.windows(false, false);
        assertFalse(lifetime.shouldClose());
        lifetime.icons(false);
        assertTrue(lifetime.shouldClose());

        // An application started in the tray never needs a window.
        var tray = new HostedApplicationLifetime(HostedApplicationLifetime.Owner.CLIENT);
        tray.icons(true);
        tray.completeLaunch("");
        assertFalse(tray.shouldClose());
        assertFalse(tray.hadWindows());
        tray.icons(false);
        assertTrue(tray.shouldClose());
    }

    @Test public void unseenApplicationRemainsSubjectToLaunchDeadline() {
        var lifetime = new HostedApplicationLifetime(HostedApplicationLifetime.Owner.CLIENT);
        lifetime.windows(true, false);
        lifetime.windows(false, false);
        lifetime.completeLaunch("");
        assertFalse(lifetime.hadWindows());
        assertFalse(lifetime.shouldClose());
    }
}
