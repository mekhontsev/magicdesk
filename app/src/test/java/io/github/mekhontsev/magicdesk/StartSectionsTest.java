package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.junit.Test;

public final class StartSectionsTest {
    private static final String OWN = "io.github.mekhontsev.magicdesk";

    private static StartMenuEntry app(String packageName) {
        final AppLaunchTarget target = AppLaunchTarget.explicit(packageName, packageName + ".Main", "");
        return StartMenuEntry.app(new AppItem(new AppProfile(0, 0), packageName, packageName, false,
                AppItem.FULLSCREEN_REASON_NONE, null, target));
    }

    private static StartMenuEntry command(String name, DesktopExecBackend backend, String path, String environment) {
        final DesktopApplicationShortcut shortcut = new DesktopCommandApplicationDraft(
                name, "true", backend, "", DesktopCommandApplicationDraft.FileArguments.NONE, "").build();
        return StartMenuEntry.desktopApplication(new DesktopApplicationRepository.Entry(
                shortcut, path, null, false, "", null, environment));
    }

    @Test public void entriesAreGroupedBySourceInThemeOrderAndEmptySectionsAreOmitted() {
        final var android = app("com.example.mail");
        final var files = app(OWN);
        final var screenshot = StartMenuEntry.action("Capture", StartMenuEntry.Action.CAPTURE_SETTINGS);
        final var termux = command("htop", DesktopExecBackend.TERMUX, "/termux/htop.desktop", "");
        final var gimp = command("GIMP (Debian)", DesktopExecBackend.APP, "/magicdesk-guest/app/debian/applications/gimp.desktop", "Debian");
        final var vim = command("Vim", DesktopExecBackend.APP, "/magicdesk-guest/app/debian/applications/vim.desktop", "Debian");
        final var arch = command("Kate", DesktopExecBackend.SHELL, "/magicdesk-guest/shell/arch/applications/kate.desktop", "Arch");
        final var desktop = command("Backup", DesktopExecBackend.SHELL, "/Desktop/backup.desktop", "");

        final var groups = StartSections.group(
                List.of(ShellComposition.Section.LINUX, ShellComposition.Section.ANDROID,
                        ShellComposition.Section.RECENT, ShellComposition.Section.MAGICDESK),
                List.of(), List.of(android, files, screenshot, termux, gimp, vim, arch, desktop), OWN);

        assertEquals(List.of("linux.shell.arch", "linux.app.debian", "android", "magicdesk", "shortcuts"),
                groups.stream().map(StartSections.Group::key).toList());
        assertEquals("Arch", groups.get(0).title());
        assertEquals(List.of("GIMP", "Vim"), groups.get(1).entries().stream().map(entry -> entry.label).toList());
        assertEquals(gimp.stableKey(), groups.get(1).entries().get(0).stableKey());
        assertEquals(List.of(files, screenshot), groups.get(3).entries());
        assertEquals(List.of(desktop), groups.get(4).entries());
    }

    @Test public void recentEntriesFormTheirOwnSectionOnlyWhereTheThemePlacesIt() {
        final var recent = List.of(app("com.example.recent"));
        final var groups = StartSections.group(
                List.of(ShellComposition.Section.ANDROID, ShellComposition.Section.RECENT),
                recent, List.of(app("com.example.mail")), OWN);
        assertEquals(List.of("android", "recent"), groups.stream().map(StartSections.Group::key).toList());
        assertEquals(recent, groups.get(1).entries());
    }

    @Test public void environmentKeyStopsAtTheEnvironment() {
        assertEquals("/magicdesk-guest/app/debian",
                StartSections.environmentKey("/magicdesk-guest/app/debian/applications/gimp.desktop"));
    }
}
