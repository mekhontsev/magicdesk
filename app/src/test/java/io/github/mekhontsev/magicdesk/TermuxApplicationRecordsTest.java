package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.Test;

public class TermuxApplicationRecordsTest {
    private static String record(String root, String relative, String body) {
        return encoded(root + '\0' + relative) + "\t" + encoded(body) + "\n";
    }
    private static String encoded(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
    private static String application(String name, String exec) {
        return "[Desktop Entry]\nType=Application\nName=" + name + "\nExec=" + exec + "\n";
    }

    @Test public void malformedFileContentsCannotChangeACommandOrRevealAShadowedEntry() {
        byte[] bytes = application("Bad", "foo!").getBytes(StandardCharsets.UTF_8);
        bytes[bytes.length - 2] = (byte) 0xff;
        var result = TermuxApplicationRecords.parse(encoded("/user/applications\0a.desktop") + "\t"
                + Base64.getEncoder().encodeToString(bytes) + "\n"
                + record("/system/applications", "a.desktop", application("Shadowed", "b"))
                + record("/system/applications", "ok.desktop", application("Valid", "ok")) + "END\n");
        assertEquals(1, result.size());
        assertEquals("Valid", result.get(0).shortcut.name);
    }

    @Test public void userHiddenEntryMasksSystemEntry() {
        var result = TermuxApplicationRecords.parse(
                record("/home/test/.local/share/applications", "firefox.desktop", application("Hidden", "firefox") + "Hidden=true\n")
                + record("/prefix/share/applications", "firefox.desktop", application("Firefox", "firefox %u")) + "END\n");
        assertTrue(result.isEmpty());
    }

    @Test public void prootRunsOnlySelectedRecipesWithGuestPathsAndNoHostAuthority() {
        String records = record("/usr/share/applications", "test.desktop",
                application("Editor", "editor %k %f") + "Path=/tmp\nIcon=/data/guest.png\n")
                + record("/usr/share/xsessions", "test.desktop", application("Session", "startxfce4"))
                + record("/usr/share/wayland-sessions", "test.desktop", application("Wayland", "weston"))
                + record("/usr/share/applications", "term.desktop", application("Text", "nano") + "Terminal=true\n")
                + "END\n";
        var environment = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.PROOT, "ubuntu");
        var entries = TermuxApplicationRecords.parse(records, environment);
        assertEquals(4, entries.size());
        assertEquals(4, entries.stream().map(item -> item.desktopFilePath).distinct().count());
        for (var entry : entries) {
            assertTrue(TermuxApplicationRecords.prootPath(entry.desktopFilePath));
            assertFalse(entry.userShortcut);
            var app = entry.shortcut;
            var request = DesktopLaunchRequest.from(app).prepareExec().exec;
            assertEquals(DesktopExecBackend.TERMUX, request.backend);
            assertTrue(request.command.contains("proot-distro login --isolated"));
            assertTrue(request.command.contains("ubuntu"));
            assertFalse(request.command.contains("magicdesk-connect"));
            if (app.terminal) {
                assertNull(request.graphics);
                assertTrue(request.command.contains("nano"));
            } else if (entry.desktopFilePath.contains("/applications/")) {
                assertFalse(request.graphics.desktop());
                assertTrue(request.command.contains("/usr/share/applications/test.desktop"));
                assertFalse(app.icon.startsWith("/"));
            } else {
                assertTrue(request.graphics.desktop());
                assertTrue(request.command.contains("MAGICDESK_ANDROID"));
                assertEquals(entry.desktopFilePath.contains("/xsessions/") ? GraphicalProtocol.X11
                        : GraphicalProtocol.WAYLAND, request.graphics.protocol());
            }
        }
        assertFalse(TermuxApplicationCommand.create().contains("proot-distro login"));
        assertTrue(TermuxApplicationCommand.proot(environment).startsWith("exec proot-distro login --isolated 'ubuntu'"));
    }

    @Test public void importsCommandsNotAndroidPrivileges() {
        var result = TermuxApplicationRecords.parse(record("/prefix/share/applications", "browser.desktop",
                application("Browser", "firefox %u") + "X-MagicDesk-Package=example.application\nX-MagicDesk-ExecBackend=shell\n") + "END\n");
        var shortcut = result.get(0).shortcut;
        assertEquals(DesktopExecBackend.TERMUX, shortcut.execBackend);
        assertNull(shortcut.launchTarget);
        assertEquals("'firefox'", DesktopLaunchRequest.from(shortcut).prepareExec().exec.command);
    }

    @Test public void literalArgumentsAreNotShellCodeEvenWithoutFieldCodes() {
        var shortcut = DesktopEntryFile.parseTermuxApplication(application("Test", "program \"$HOME\" \"a;b\" \"\""));
        assertEquals("'program' '$HOME' 'a;b' ''", DesktopLaunchRequest.from(shortcut).prepareExec().exec.command);
        assertEquals(DesktopExecBackend.TERMUX, ((DesktopApplicationShortcut) DesktopEntryFile.parse(
                DesktopEntryFile.encodeApplication(shortcut))).execBackend);
    }

    @Test public void requiresCompleteAndValidTransport() {
        assertThrows(IllegalArgumentException.class, () -> TermuxApplicationRecords.parse(""));
        assertThrows(IllegalArgumentException.class, () -> TermuxApplicationRecords.parse("bad\nEND\n"));
        String row = record("/user/applications", "a.desktop", application("A", "a"));
        assertThrows(IllegalArgumentException.class, () -> TermuxApplicationRecords.parse(row.stripTrailing() + "END\n"));
        assertThrows(IllegalArgumentException.class, () -> TermuxApplicationRecords.parse(row.repeat(257) + "END\n"));
        assertTrue(TermuxApplicationRecords.parse("END\n").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> TermuxApplicationRecords.parse(
                record("relative/applications", "a.desktop", application("A", "a")) + "END\n"));
        for (String invalid : new String[]{"/a.desktop", "../a.desktop", "sub/../a.desktop", "bad\0name.desktop"})
            assertThrows(IllegalArgumentException.class, () -> TermuxApplicationRecords.parse(
                    record("/user/applications", invalid, application("A", "a")) + "END\n"));
    }

    @Test public void presentationIsIndependentFromTheExecutor() {
        assertEquals(3, DesktopExecBackend.values().length);
        assertEquals(DesktopExecBackend.APP, DesktopExecBackend.parse("app"));
        assertThrows(IllegalArgumentException.class, () -> DesktopExecBackend.parse("x11"));
    }

    @Test public void decodingPublishesSuccessAndFailureOnlyOnTheCatalogOwner() {
        for (String output : new String[]{"END\n", "truncated"}) {
            var work = new java.util.ArrayDeque<Runnable>();
            var main = new java.util.ArrayDeque<Runnable>();
            var deliveries = new java.util.ArrayList<Boolean>();
            TermuxApplicationSource.decode(output, null, work::add, main::add, (entries, error, available) -> {
                assertTrue(entries.isEmpty());
                assertEquals(available, error.isEmpty());
                deliveries.add(available);
            });
            assertTrue(main.isEmpty());
            work.remove().run();
            assertTrue(deliveries.isEmpty());
            main.remove().run();
            assertEquals(java.util.List.of(output.equals("END\n")), deliveries);
            assertTrue(work.isEmpty() && main.isEmpty());
        }
    }

    @Test public void terminalEntryUsesExistingTermuxConsoleWithoutAnXServer() {
        var shortcut = DesktopEntryFile.parseTermuxApplication(application("Editor", "editor \"a b.txt\"")
                + "Terminal=true\nPath=/work dir\n");
        var request = DesktopLaunchRequest.from(shortcut).prepareExec();
        assertNull(request.exec.graphics);
        assertEquals(DesktopExecBackend.TERMUX, request.exec.backend);
        assertTrue(request.exec.terminal);
        assertEquals("'editor' 'a b.txt'", request.exec.command);
        assertEquals("/work dir", request.exec.workingDirectory);
        assertNull(request.androidLaunch);
    }

    @Test public void noDisplayAndNonApplicationEntriesAreNotImported() {
        assertNull(DesktopEntryFile.parseTermuxApplication(application("Hidden", "hidden") + "NoDisplay=true\n"));
        assertNull(DesktopEntryFile.parseTermuxApplication("[Desktop Entry]\nType=Link\nName=Link\nURL=https://example.org\n"));
    }

    @Test public void nestedDesktopIdentityMatchesItsFlatXdgOverride() {
        var result = TermuxApplicationRecords.parse(
                record("/home/test/.local/share/applications", "editors-main.desktop", application("Override", "one"))
                + record("/prefix/share/applications", "editors/main.desktop", application("Installed", "two")) + "END\n");
        assertEquals(1, result.size());
        assertEquals("Override", result.get(0).shortcut.name);
    }
}
