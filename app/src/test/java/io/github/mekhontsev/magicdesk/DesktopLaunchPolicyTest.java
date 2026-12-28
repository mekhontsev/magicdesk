package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.junit.Test;

public final class DesktopLaunchPolicyTest {
    @Test public void transferUsesDestinationModeWithoutDiscardingItsFloatingHistory() {
        var bounds = new RelativeWindowBounds(100, 200, 5100, 5200);
        var saved = new AppWindowState(AppWindowState.Mode.FULLSCREEN, bounds);
        var fullscreen = DesktopLaunchPresentation.forTransfer(saved);
        assertEquals(DesktopLaunchMode.FULLSCREEN, fullscreen.mode);
        assertNull(fullscreen.bounds);
        assertSame(bounds, saved.windowBounds);
        for (var mode : new AppWindowState.Mode[]{null, AppWindowState.Mode.WINDOWED}) {
            var window = DesktopLaunchPresentation.forTransfer(saved.withMode(mode));
            assertEquals(DesktopLaunchMode.WINDOWED, window.mode);
            assertSame(bounds, window.bounds);
        }
        assertEquals(DesktopLaunchMode.WINDOWED, DesktopLaunchPresentation.forTransfer(
                new AppWindowState(AppWindowState.Mode.WINDOWED, null)).mode);
        assertEquals(DesktopLaunchMode.AUTO, DesktopLaunchPresentation.forTransfer(null).mode);
    }

    private DesktopLaunchPolicy resolve(DesktopLaunchPresentation request, AppWindowState saved,
            DesktopLaunchMode live, boolean phone, boolean enabled) {
        return DesktopLaunchPolicy.resolve(request, saved, live, true, true, phone, enabled);
    }

    @Test public void phoneDefaultIsOptInAndDoesNotAffectExternalWorkspaces() {
        var request = DesktopLaunchPresentation.automatic();
        assertEquals(DesktopLaunchMode.WINDOWED, resolve(request, null, null, true, false).mode);
        assertEquals(DesktopLaunchMode.WINDOWED, resolve(request, null, null, false, true).mode);
        assertEquals(DesktopLaunchMode.FULLSCREEN, resolve(request, null, null, true, true).mode);
    }

    @Test public void explicitAndSavedPresentationPrecedePhoneDefault() {
        var bounds = new RelativeWindowBounds(0, 0, 5000, 5000);
        var saved = new AppWindowState(AppWindowState.Mode.WINDOWED, bounds);
        var decision = resolve(DesktopLaunchPresentation.automatic(), saved, null, true, true);
        assertEquals(DesktopLaunchMode.WINDOWED, decision.mode);
        assertSame(bounds, decision.bounds);
        assertTrue(decision.explicitWindowed);
        assertEquals(DesktopLaunchMode.FULLSCREEN, resolve(
                DesktopLaunchPresentation.forMode(DesktopLaunchMode.FULLSCREEN), saved, null, true, false).mode);
        assertEquals(DesktopLaunchMode.WINDOWED, resolve(
                DesktopLaunchPresentation.forMode(DesktopLaunchMode.WINDOWED), null, null, true, true).mode);
        assertEquals(DesktopLaunchMode.WINDOWED, resolve(DesktopLaunchPresentation.automatic(),
                new AppWindowState(null, bounds), null, true, true).mode);
    }

    @Test public void immersiveApplicationsOpenWindowedUnlessTheyAreGamesOrUnresizable() {
        int immersive = android.content.pm.ActivityInfo.FLAG_IMMERSIVE;
        int game = android.content.pm.ApplicationInfo.CATEGORY_GAME;
        assertEquals(AppItem.FULLSCREEN_REASON_GAME, LauncherAppRepository.fullscreenPreference(immersive, null, game));
        assertEquals(AppItem.FULLSCREEN_REASON_UNRESIZEABLE, LauncherAppRepository.fullscreenPreference(immersive, 0, -1));
        assertEquals(AppItem.FULLSCREEN_REASON_IMMERSIVE, LauncherAppRepository.fullscreenPreference(immersive, null, -1));
        assertTrue(DesktopLaunchPolicy.prefersWindowed(true, AppItem.FULLSCREEN_REASON_NONE));
        assertTrue(DesktopLaunchPolicy.prefersWindowed(true, AppItem.FULLSCREEN_REASON_IMMERSIVE));
        assertFalse(DesktopLaunchPolicy.prefersWindowed(true, AppItem.FULLSCREEN_REASON_GAME));
        assertFalse(DesktopLaunchPolicy.prefersWindowed(true, AppItem.FULLSCREEN_REASON_UNRESIZEABLE));
        assertFalse(DesktopLaunchPolicy.prefersWindowed(false, AppItem.FULLSCREEN_REASON_IMMERSIVE));

        var automatic = DesktopLaunchPresentation.automatic();
        assertEquals(DesktopLaunchMode.WINDOWED, DesktopLaunchPolicy.resolve(automatic, null, null,
                true, DesktopLaunchPolicy.prefersWindowed(true, AppItem.FULLSCREEN_REASON_IMMERSIVE),
                false, false).mode);
        assertEquals(DesktopLaunchMode.FULLSCREEN, DesktopLaunchPolicy.resolve(automatic, null, null,
                true, DesktopLaunchPolicy.prefersWindowed(true, AppItem.FULLSCREEN_REASON_GAME),
                false, false).mode);
    }

    @Test public void liveTasksKeepTheirModeUnlessExplicitlyRequested() {
        var automatic = DesktopLaunchPresentation.automatic();
        assertEquals(DesktopLaunchMode.WINDOWED,
                resolve(automatic, null, DesktopLaunchMode.WINDOWED, true, true).mode);
        assertEquals(DesktopLaunchMode.FULLSCREEN,
                resolve(automatic, null, DesktopLaunchMode.FULLSCREEN, true, false).mode);
        assertFalse(resolve(automatic, null, DesktopLaunchMode.WINDOWED, true, true).explicitWindowed);
        assertEquals(DesktopLaunchMode.FULLSCREEN, resolve(
                automatic.withInstancePolicy(DesktopTaskInstancePolicy.CREATE_NEW), null,
                DesktopLaunchMode.WINDOWED, true, true).mode);
    }
}
