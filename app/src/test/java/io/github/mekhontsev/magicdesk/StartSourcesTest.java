package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

public final class StartSourcesTest {
    private static StartMenuEntry app(String packageName) {
        final AppLaunchTarget target = AppLaunchTarget.explicit(packageName, packageName + ".Main", "");
        return StartMenuEntry.app(new AppItem(new AppProfile(0, 0), packageName, packageName, false,
                AppItem.FULLSCREEN_REASON_NONE, null, target));
    }

    private static StartMenuEntry command(DesktopExecBackend backend, String path) {
        var shortcut = new DesktopCommandApplicationDraft("Test", "true", backend, "",
                DesktopCommandApplicationDraft.FileArguments.NONE, "").build();
        return StartMenuEntry.desktopApplication(new DesktopApplicationRepository.Entry(shortcut, path, null));
    }

    @Test public void sourceIsIdentityNotCommandOrDisplayName() {
        String own = "io.github.mekhontsev.magicdesk";
        assertEquals(ShellComposition.Section.ANDROID, StartEntrySource.of(app("example.mail"), own));
        assertEquals(ShellComposition.Section.MAGICDESK, StartEntrySource.of(app(own), own));
        assertEquals(ShellComposition.Section.TERMUX, StartEntrySource.of(command(DesktopExecBackend.TERMUX, "native.desktop"), own));
        for (var executor : List.of(DesktopExecBackend.APP, DesktopExecBackend.SHELL, DesktopExecBackend.TERMUX))
            assertEquals(ShellComposition.Section.LINUX, StartEntrySource.of(command(executor,
                    "/magicdesk-guest/app/debian/applications/editor.desktop"), own));
        assertEquals(ShellComposition.Section.SHORTCUTS, StartEntrySource.of(command(DesktopExecBackend.SHELL, "/Desktop/backup.desktop"), own));
    }

    @Test public void combinedOrIndividualSourcesButNotBoth() {
        var linux = ShellComposition.Section.LINUX;
        var apps = ShellComposition.Section.APPS;
        assertTrue(ShellComposition.Start.validSections(List.of(linux)));
        assertTrue(ShellComposition.Start.validSections(List.of(apps)));
        assertFalse(ShellComposition.Start.validSections(List.of(apps, linux)));
        assertFalse(ShellComposition.Start.validSections(List.of(linux, linux)));
        assertFalse(ShellComposition.Start.validSections(List.of(ShellComposition.Section.TOOLS)));
    }

    @Test public void onlyTheRequestedColdSourceBlocksBrowsing() {
        var loading = new ApplicationCatalogSource.Snapshot<DesktopApplicationRepository.Entry>(
                List.of(), false, true, "");
        var refreshing = new ApplicationCatalogSource.Snapshot<DesktopApplicationRepository.Entry>(
                List.of(), true, true, "");
        var empty = new ApplicationCatalogSource.Snapshot<DesktopApplicationRepository.Entry>(
                List.of(), true, false, "");
        var android = new ApplicationCatalogSource.Snapshot<AppItem>(List.of(), false, true, "");
        var snapshot = new ApplicationCatalog.Snapshot(android, refreshing, loading);
        assertTrue(StartEntrySource.pending("LINUX", snapshot));
        assertTrue(StartEntrySource.pending("LINUX:app:id", snapshot));
        assertFalse(StartEntrySource.pending("TERMUX", snapshot));
        assertFalse(StartEntrySource.pending("APPS", snapshot));
        var completed = new ApplicationCatalog.Snapshot(android, loading, empty);
        assertTrue(StartEntrySource.pending("TERMUX", completed));
        assertFalse(StartEntrySource.pending("LINUX:app:id", completed));
        assertFalse(new StartEntrySource(ShellComposition.Section.LINUX, null).needsAndroid());
        assertTrue(StartEntrySource.ALL.needsAndroid());
    }

    @Test public void browsingFiltersKeepOrderAndLeaveTheSharedCatalogIntact() {
        var mail = app("example.mail");
        var own = StartMenuEntry.terminals("Console");
        var other = app("example.other");
        var backup = command(DesktopExecBackend.SHELL, "/Desktop/backup.desktop");
        var catalog = List.of(mail, own, other, backup);
        var choices = StartEntrySource.choices(catalog, "magicdesk", "ANDROID");
        assertEquals(List.of("APPS", "ANDROID", "MAGICDESK", "SHORTCUTS"),
                choices.sources().stream().map(StartEntrySource::key).toList());
        assertEquals(List.of(mail, other), choices.selected().filter(catalog, "magicdesk"));
        assertSame(catalog, StartEntrySource.ALL.filter(catalog, "magicdesk"));
        for (String missing : List.of("TERMUX", "LINUX", "unknown"))
            assertEquals(StartEntrySource.ALL, StartEntrySource.choices(catalog, "magicdesk", missing).selected());
    }

    @Test public void distinctSettingsPagesAreDistinctLaunchEntriesEvenWithoutDesktopFiles() {
        var page = AndroidSettingsPages.PAGES.get(0);
        var other = AndroidSettingsPages.PAGES.get(1);
        var first = AndroidSettingsPages.shortcut(page, "Settings", "android.settings");
        var second = AndroidSettingsPages.shortcut(other, "Settings", "android.settings");
        assertNotEquals(StartMenuEntry.desktopApplication(new DesktopApplicationRepository.Entry(first, "", null)).stableKey(),
                StartMenuEntry.desktopApplication(new DesktopApplicationRepository.Entry(second, "", null)).stableKey());
        assertTrue(AndroidSettingsPages.isPage(first, ""));
        assertFalse(AndroidSettingsPages.isPage(first, "/Desktop/user.desktop"));
    }
}
