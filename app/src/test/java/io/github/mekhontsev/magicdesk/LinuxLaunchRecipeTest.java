package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class LinuxLaunchRecipeTest {
    @Test public void shortcutsRetainExplicitCommandAccessForEveryPresentation() {
        for (var kind : List.of(LinuxLaunchRecipe.Kind.MANAGED_GUEST, LinuxLaunchRecipe.Kind.PROOT)) {
            for (var presentation : LinuxLaunchRecipe.Presentation.values()) {
                for (var protocol : GraphicalProtocol.values()) {
                    var environment = new LinuxLaunchRecipe.Environment(kind, kind == LinuxLaunchRecipe.Kind.PROOT ? "debian" : "/store",
                            kind == LinuxLaunchRecipe.Kind.PROOT ? DesktopExecBackend.TERMUX : DesktopExecBackend.SHELL, "", true);
                    var shortcut = LinuxLaunchRecipe.build("Guest commands", environment, "magicdesk list_tasks", "", "", presentation, protocol);
                    assertTrue(shortcut.exec.contains(kind == LinuxLaunchRecipe.Kind.PROOT ? "magicdesk-connect" : "--magicdesk"));
                    assertFalse(shortcut.exec.contains("127.0.0.1"));
                }
            }
        }
    }
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void readsOnlyInstalledNamesAndRejectsHumanOutput() {
        assertEquals(List.of("alpine", "ubuntu"), LinuxLaunchRecipe.parseInstalledProot("ubuntu\r\nalpine\nubuntu\n"));
        assertTrue(LinuxLaunchRecipe.parseInstalledProot("\n").isEmpty());
        for (String bad : List.of("Installed containers:", "-ubuntu", "ubuntu;id", "../ubuntu", "x".repeat(129)))
            assertThrows(IllegalArgumentException.class, () -> LinuxLaunchRecipe.parseInstalledProot(bad));
    }

    @Test public void terminalWithoutCommandEntersLoginShellWithoutX11() throws Exception {
        var shortcut = recipe("", "", LinuxLaunchRecipe.Presentation.TERMINAL);
        assertTrue(shortcut.terminal);
        assertNull(shortcut.graphics);
        assertEquals(List.of("login", "--isolated", "ubuntu"), arguments(shortcut));
        assertFalse(shortcut.exec.contains("DISPLAY"));
    }

    @Test public void terminalCommandAndGuestDirectoryStayLiteral() throws Exception {
        String command = "printf '%s\\n' \"$HOME\"; echo 'a b'";
        var shortcut = recipe(command, "/root/a ' b", LinuxLaunchRecipe.Presentation.TERMINAL);
        assertEquals(List.of("login", "--isolated", "--work-dir", "/root/a ' b", "ubuntu",
                "--", "/bin/sh", "-lc", command), arguments(shortcut));
        assertFalse(DesktopExecTemplate.acceptsArguments(shortcut.exec));
    }

    @Test public void graphicalRecipesUseDynamicSocketAuthorizationAndOwnGuestSession() throws Exception {
        for (var mode : List.of(LinuxLaunchRecipe.Presentation.APPLICATION, LinuxLaunchRecipe.Presentation.DESKTOP)) {
            var shortcut = recipe("xfce4-session", "", mode);
            assertFalse(shortcut.terminal);
            assertEquals(mode == LinuxLaunchRecipe.Presentation.DESKTOP, shortcut.graphics != null && shortcut.graphics.desktop());
            var args = arguments(shortcut);
            var expected = new java.util.ArrayList<>(List.of("login", "--isolated", "--shared-tmp", "--bind",
                    "/private/runtime ' dir:/tmp/magicdesk-x11", "--env", "DISPLAY=:37", "--env", "XAUTHORITY=/tmp/magicdesk-x11/Xauthority",
                    "--bind", "/apk/helper:/tmp/magicdesk-guest-files",
                    "--env", "MAGICDESK_GUEST_FILES_SOCKET=channel", "--env", "MAGICDESK_GUEST_FILES_TOKEN=secret"));
            if (mode == LinuxLaunchRecipe.Presentation.APPLICATION) expected.addAll(appearanceArguments());
            expected.addAll(List.of("ubuntu", "--", "/tmp/magicdesk-guest-files", "--session", "x11", "--files", "--"));
            if (mode == LinuxLaunchRecipe.Presentation.APPLICATION) expected.addAll(List.of("/tmp/magicdesk-linux-settings", "--"));
            expected.addAll(List.of("/bin/sh", "-c", "xfce4-session"));
            assertEquals(expected, args);
            assertFalse(shortcut.exec.contains("md_session_cleanup"));
            var parsed = DesktopEntryFile.parseTermuxApplication(DesktopEntryFile.encodeApplication(shortcut));
            assertNotNull(parsed);
            assertEquals(shortcut.exec, parsed.exec);
            assertEquals(shortcut.graphics.desktop(), parsed.graphics.desktop());
            assertEquals(shortcut.graphics.fileEnvironment(), parsed.graphics.fileEnvironment());
        }
    }

    @Test public void rejectsIncompleteOrOversizedRecipes() {
        assertThrows(IllegalArgumentException.class, () -> LinuxLaunchRecipe.parseInstalledProot("debian\0\n"));
        assertThrows(IllegalArgumentException.class, () ->
                new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.SCRIPT,"/bin/sh\0"));
        assertThrows(IllegalArgumentException.class, () -> LinuxLaunchRecipe.build("Console",
                new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.PROOT,"debian"),
                "sh","/","user\0", LinuxLaunchRecipe.Presentation.TERMINAL));
        assertThrows(IllegalArgumentException.class, () -> recipe("", "", LinuxLaunchRecipe.Presentation.APPLICATION));
        assertThrows(IllegalArgumentException.class, () -> recipe("id", "relative", LinuxLaunchRecipe.Presentation.TERMINAL));
        assertThrows(IllegalArgumentException.class, () -> recipe("'".repeat(2000), "", LinuxLaunchRecipe.Presentation.DESKTOP));
    }

    @Test public void waylandGuestsBindTheSelectedSocketAndShareFileAccessWithoutX11() throws Exception {
        for (var mode : List.of(LinuxLaunchRecipe.Presentation.APPLICATION, LinuxLaunchRecipe.Presentation.DESKTOP)) {
            var shortcut = LinuxLaunchRecipe.build("Guest Wayland", proot(), "weston --backend=wayland --renderer=pixman",
                    "", "alice", mode, GraphicalProtocol.WAYLAND);
            var args = arguments(shortcut);
            var expected = new java.util.ArrayList<>(List.of("login", "--isolated", "--user", "alice", "--bind",
                    "/private/wayland ' dir:/tmp/magicdesk-wayland", "--env", "WAYLAND_DISPLAY=/tmp/magicdesk-wayland/wayland-0",
                    "--bind", "/apk/helper:/tmp/magicdesk-guest-files", "--env", "MAGICDESK_GUEST_FILES_SOCKET=channel",
                    "--env", "MAGICDESK_GUEST_FILES_TOKEN=secret"));
            if (mode == LinuxLaunchRecipe.Presentation.APPLICATION) expected.addAll(appearanceArguments());
            expected.addAll(List.of("ubuntu", "--", "/tmp/magicdesk-guest-files", "--session", "wayland", "--files", "--"));
            if (mode == LinuxLaunchRecipe.Presentation.APPLICATION) expected.addAll(List.of("/tmp/magicdesk-linux-settings", "--"));
            expected.addAll(List.of("/bin/sh", "-c", "weston --backend=wayland --renderer=pixman"));
            assertEquals(expected, args);
            assertFalse(shortcut.exec.contains("XAUTHORITY"));
            assertFalse(shortcut.exec.contains("MAGICDESK_X11"));
            assertEquals(GraphicalProtocol.WAYLAND, shortcut.graphics.protocol());
            assertEquals(mode == LinuxLaunchRecipe.Presentation.DESKTOP, shortcut.graphics.desktop());
            var parsed = DesktopEntryFile.parseTermuxApplication(DesktopEntryFile.encodeApplication(shortcut));
            assertEquals(shortcut.graphics, parsed.graphics);
            assertEquals(shortcut.exec, parsed.exec);
        }
    }

    private DesktopApplicationShortcut recipe(String command, String directory, LinuxLaunchRecipe.Presentation mode) {
        return LinuxLaunchRecipe.build("Linux", proot(), command, directory, "", mode);
    }

    private static LinuxLaunchRecipe.Environment proot() {
        return new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.PROOT, "ubuntu");
    }

    private static List<String> appearanceArguments() {
        return List.of("--bind", "/apk/settings:/tmp/magicdesk-linux-settings", "--env",
                "MAGICDESK_APPEARANCE_SOCKET=appearance", "--env", "MAGICDESK_APPEARANCE_TOKEN=preference-secret");
    }

    @Test public void fileEnvironmentIsSharedByGuestApplicationsButNotOtherGuestsOrUsers() {
        var mode = LinuxLaunchRecipe.Presentation.APPLICATION;
        var one = LinuxLaunchRecipe.build("Calc", proot(), "libreoffice --calc", "", "alice", mode);
        var two = LinuxLaunchRecipe.build("Writer", proot(), "libreoffice --writer", "/tmp", "alice", mode);
        var otherUser = LinuxLaunchRecipe.build("Calc", proot(), "libreoffice --calc", "", "bob", mode);
        var otherGuest = LinuxLaunchRecipe.build("Calc", new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.PROOT, "debian"),
                "libreoffice --calc", "", "alice", mode);
        assertEquals(one.graphics.fileEnvironment(), two.graphics.fileEnvironment());
        assertNotEquals(one.graphics.fileEnvironment(), otherUser.graphics.fileEnvironment());
        assertNotEquals(one.graphics.fileEnvironment(), otherGuest.graphics.fileEnvironment());
        assertNotEquals(new RecentApplicationStore.Entry(one, "", "com.termux", 1).key(),
                new RecentApplicationStore.Entry(one.withGraphics(new GraphicalLaunchOptions(false, "")), "", "com.termux", 1).key());
    }


    @Test public void selectedGuestUserIsAnArgumentForEveryPresentation() throws Exception {
        for (var mode : LinuxLaunchRecipe.Presentation.values()) {
            var shortcut = LinuxLaunchRecipe.build("Linux", proot(), "id", "", "ubuntu", mode);
            assertEquals(List.of("login", "--isolated", "--user", "ubuntu"), arguments(shortcut).subList(0, 4));
        }
        for (String user : List.of("--root", "a;id", "a b", "../root", "a\nb"))
            assertThrows(IllegalArgumentException.class, () -> LinuxLaunchRecipe.build("Linux", proot(), "", "", user,
                    LinuxLaunchRecipe.Presentation.TERMINAL));
    }

    @Test public void customLauncherUsesTheSameUserDirectoryAndGuestCommandContract() throws Exception {
        Path launcher = unixHome().resolve("enter ' linux%$script");
        var environment = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.SCRIPT, launcher.toString());
        for (var mode : LinuxLaunchRecipe.Presentation.values()) {
            var shortcut = LinuxLaunchRecipe.build("Linux", environment, "printf '%s' \"$HOME\"", "/home/a ' b", "alice", mode);
            var args = arguments(shortcut, launcher);
            var expected = new java.util.ArrayList<>(List.of("--user", "alice", "--work-dir", "/home/a ' b", "--"));
            if (mode != LinuxLaunchRecipe.Presentation.TERMINAL) {
                expected.addAll(List.of("/tmp/magicdesk-guest-files", "--session", "x11", "--files", "--"));
                if (mode == LinuxLaunchRecipe.Presentation.APPLICATION) expected.addAll(List.of("/tmp/magicdesk-linux-settings", "--"));
            }
            expected.addAll(List.of("/bin/sh", mode == LinuxLaunchRecipe.Presentation.TERMINAL ? "-lc" : "-c"));
            assertEquals(expected, args.subList(0, args.size() - 1));
            assertFalse(shortcut.exec.contains("proot-distro"));
            assertFalse(shortcut.exec.contains("su -c"));
            assertEquals(mode == LinuxLaunchRecipe.Presentation.TERMINAL, shortcut.terminal);
            assertEquals(mode == LinuxLaunchRecipe.Presentation.DESKTOP, shortcut.graphics != null && shortcut.graphics.desktop());
            assertEquals("printf '%s' \"$HOME\"", args.get(args.size() - 1));
            assertEquals(shortcut.exec, DesktopEntryFile.parseTermuxApplication(DesktopEntryFile.encodeApplication(shortcut)).exec);
        }
    }

    @Test public void customLoginShellDoesNotInventArgumentsOrRequireX11() throws Exception {
        Path launcher = unixHome().resolve("enter-linux");
        var environment = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.SCRIPT, launcher.toString());
        var shortcut = LinuxLaunchRecipe.build("Linux", environment, "", "", "", LinuxLaunchRecipe.Presentation.TERMINAL);
        assertTrue(arguments(shortcut, launcher).isEmpty());
        assertFalse(shortcut.exec.contains("DISPLAY"));
        assertFalse(shortcut.exec.contains("dbus"));
        for (String bad : List.of("", "relative", "~/enter-linux", "/bad\0file"))
            assertThrows(IllegalArgumentException.class, () -> new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.SCRIPT, bad));
    }

    private List<String> arguments(DesktopApplicationShortcut shortcut) throws Exception {
        Path bin = Files.createTempDirectory(unixHome(), "bin");
        return arguments(shortcut, bin.resolve("proot-distro"));
    }

    @Test public void preparedLinuxHasTheSameRecipeWithEitherExecutor() throws Exception {
        Path launcher = unixHome().resolve("enter-linux");
        for (var backend : DesktopExecBackend.values()) {
            for (var protocol : GraphicalProtocol.values()) {
                var environment = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.SCRIPT,
                        launcher.toString(), backend, "/linux/usr/share/X11/xkb");
                for (var mode : LinuxLaunchRecipe.Presentation.values()) {
                    var app = LinuxLaunchRecipe.build("Alpine", environment, "id", "/home/test", "test", mode, protocol);
                    assertEquals(backend, app.execBackend);
                    var parsed = (DesktopApplicationShortcut) DesktopEntryFile.parse(DesktopEntryFile.encodeApplication(app));
                    assertNotNull(parsed);
                    assertEquals(backend, parsed.execBackend);
                    assertEquals(app.graphics, parsed.graphics);
                    assertEquals(arguments(app, launcher), arguments(parsed, launcher));
                    var recent = new RecentApplicationStore.Entry(app, "", backend == DesktopExecBackend.TERMUX ? "com.termux" : "", 1);
                    assertEquals(recent.key(), DesktopEntryFile.parseRecent(DesktopEntryFile.encodeRecent(recent)).key());
                }
            }
        }
    }

    @Test public void userAndShellCanUseBuiltInKeyboardDataWithoutTermux() {
        for (var backend : List.of(DesktopExecBackend.APP, DesktopExecBackend.SHELL)) {
            var environment = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.SCRIPT, "/enter-linux", backend, "");
            assertNull(LinuxLaunchRecipe.build("Linux", environment, "", "", "", LinuxLaunchRecipe.Presentation.TERMINAL).graphics);
            for (var protocol : GraphicalProtocol.values()) {
                var app = LinuxLaunchRecipe.build("Linux", environment, "xterm", "", "",
                        LinuxLaunchRecipe.Presentation.APPLICATION, protocol);
                assertEquals("", app.graphics.keyboardDirectory());
                assertEquals(backend, app.execBackend);
            }
        }
        assertThrows(IllegalArgumentException.class, () -> new LinuxLaunchRecipe.Environment(
                LinuxLaunchRecipe.Kind.PROOT, "ubuntu", DesktopExecBackend.SHELL, ""));
    }

    @Test public void guestRuntimeSharesNormalEntriesWithoutTermuxOrAnInventedExecutor() {
        var environment = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.MANAGED_GUEST,
                "/prepared/store ' one", DesktopExecBackend.SHELL, "/prepared/xkb");
        for (var protocol : GraphicalProtocol.values()) for (var mode : LinuxLaunchRecipe.Presentation.values()) {
            var app = LinuxLaunchRecipe.build("Guest", environment, "printf '%s' \"$HOME\"", "/tmp", "", mode,
                    protocol);
            assertEquals(DesktopExecBackend.SHELL, app.execBackend);
            assertEquals(mode == LinuxLaunchRecipe.Presentation.TERMINAL, app.terminal);
            assertFalse(app.exec.contains("proot"));
            assertEquals(!app.terminal, app.exec.contains("--session"));
            assertEquals(mode == LinuxLaunchRecipe.Presentation.DESKTOP,
                    app.exec.contains("--exit-with-command"));
            assertFalse(app.exec.contains("unix:abstract="));
            assertTrue(app.exec.contains("shroot"));
            var parsed = (DesktopApplicationShortcut) DesktopEntryFile.parse(DesktopEntryFile.encodeApplication(app));
            assertEquals(app.exec, parsed.exec);
            assertEquals(app.graphics, parsed.graphics);
            if (!app.terminal) {
                assertFalse(app.graphics.fileEnvironment().isEmpty());
                assertEquals(GraphicalConnectionMode.ROUTED, app.graphics.connectionMode());
                assertTrue(app.exec.contains(protocol == GraphicalProtocol.X11 ? "--socket-resource-path" : "--socket-path"));
                assertEquals(protocol == GraphicalProtocol.X11, app.exec.contains("--socket-resource-abstract"));
                // Only individual applications receive the appearance provider; desktops keep their own.
                assertEquals(mode == LinuxLaunchRecipe.Presentation.APPLICATION, app.exec.contains(
                        GuestGraphicalConnection.SETTINGS_HELPER + "' '--' '/bin/sh' '-c'"));
            }
        }
        for (String user : List.of("root", "1000:100", "nobody:nogroup")) {
            var entry = LinuxLaunchRecipe.build("Guest", environment, "id", "", user,
                    LinuxLaunchRecipe.Presentation.TERMINAL);
            assertTrue(entry.exec.contains("--user"));
            assertTrue(entry.exec.contains(user));
        }
        var root = LinuxLaunchRecipe.build("Guest", environment, "app", "", "root",
                LinuxLaunchRecipe.Presentation.APPLICATION);
        var nobody = LinuxLaunchRecipe.build("Guest", environment, "app", "", "nobody",
                LinuxLaunchRecipe.Presentation.APPLICATION);
        assertNotEquals(root.graphics.fileEnvironment(), nobody.graphics.fileEnvironment());
        for (String user : List.of("-1", "root:", ":0", "a:b:c", "root --bind /"))
            assertThrows(IllegalArgumentException.class, () -> LinuxLaunchRecipe.build("Guest", environment,
                    "id", "", user, LinuxLaunchRecipe.Presentation.TERMINAL));
    }

    @Test public void separateEnvironmentsKeepTheirMethodRootAndPresentation() throws Exception {
        var environments = List.of(
                new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.PROOT, "ubuntu"),
                new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.PROOT, "debian"),
                new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.SCRIPT, "/chroot/debian/enter", DesktopExecBackend.SHELL, "/xkb"),
                new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.SCRIPT, "/chroot/alpine/enter", DesktopExecBackend.SHELL, "/xkb"),
                new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.MANAGED_GUEST, "/guest/debian", DesktopExecBackend.SHELL, "/xkb"),
                new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.MANAGED_GUEST, "/guest/ubuntu", DesktopExecBackend.SHELL, "/xkb"));
        var executor = java.util.concurrent.Executors.newFixedThreadPool(environments.size());
        try {
            var results = executor.invokeAll(environments.stream().map(environment ->
                    (java.util.concurrent.Callable<DesktopApplicationShortcut>) () -> LinuxLaunchRecipe.build(
                            "Linux", environment, "app", "/tmp", "", LinuxLaunchRecipe.Presentation.APPLICATION,
                            GraphicalProtocol.WAYLAND)).toList());
            var identities = new java.util.HashSet<String>();
            for (int i = 0; i < environments.size(); ++i) {
                var environment = environments.get(i);
                var shortcut = results.get(i).get();
                assertEquals(environment.backend(), shortcut.execBackend);
                assertTrue(shortcut.exec.contains(environment.target()));
                assertTrue(identities.add(shortcut.graphics.fileEnvironment()));
                assertEquals(shortcut.graphics, DesktopEntryFile.parseTermuxApplication(
                        DesktopEntryFile.encodeApplication(shortcut)).graphics);
                assertFalse(shortcut.exec.contains("su -c"));
            }
        } finally { executor.shutdownNow(); }
    }

    private Path unixHome() {
        assumeTrue(!System.getProperty("os.name").startsWith("Windows"));
        return temporary.getRoot().toPath();
    }

    private List<String> arguments(DesktopApplicationShortcut shortcut, Path launcher) throws Exception {
        return arguments(shortcut, launcher, java.util.Map.of());
    }

    @Test public void windowRequestsDoNotDependOnAutomationOrReachIndividualApps() throws Exception {
        var env = java.util.Map.of("MAGICDESK_ANDROID", "/apk/helper dir/android",
                "MAGICDESK_WINDOW_SOCKET", "only-windows", "MAGICDESK_WINDOW_TOKEN", "nonce");
        var desktop = arguments(recipe("desktop", "", LinuxLaunchRecipe.Presentation.DESKTOP),
                unixHome().resolve("proot-distro"), env);
        assertTrue(desktop.contains("/apk/helper dir/android:/tmp/magicdesk-android"));
        assertTrue(desktop.contains("MAGICDESK_ANDROID=/tmp/magicdesk-android"));
        assertTrue(desktop.contains("MAGICDESK_WINDOW_SOCKET=only-windows"));
        assertTrue(desktop.contains("MAGICDESK_WINDOW_TOKEN=nonce"));
        assertFalse(desktop.stream().anyMatch(a -> a.startsWith("MAGICDESK_AUTOMATION_")));
        var app = arguments(recipe("app", "", LinuxLaunchRecipe.Presentation.APPLICATION),
                unixHome().resolve("proot-distro"), env);
        assertFalse(app.stream().anyMatch(a -> a.startsWith("MAGICDESK_WINDOW_") || a.startsWith("MAGICDESK_ANDROID=")));
    }

    @Test public void automationHelpersAreMappedTogetherInsideProotOnly() throws Exception {
        var shortcut = recipe("app", "", LinuxLaunchRecipe.Presentation.APPLICATION);
        var args = arguments(shortcut, unixHome().resolve("proot-distro"), java.util.Map.of(
                "MAGICDESK_AUTOMATION_HELPER", "/apk/helper dir/libmagicdesk_linux_settings.so",
                "MAGICDESK_AUTOMATION_SOCKET", "automation", "MAGICDESK_AUTOMATION_TOKEN", "nonce"));
        assertTrue(args.contains("/apk/helper dir:/tmp/magicdesk-automation"));
        assertTrue(args.contains("MAGICDESK_AUTOMATION_HELPER=/tmp/magicdesk-automation/libmagicdesk_linux_settings.so"));
        assertTrue(args.contains("MAGICDESK_AUTOMATION_SOCKET=automation"));
        assertTrue(args.contains("MAGICDESK_AUTOMATION_TOKEN=nonce"));
        assertFalse(shortcut.graphics.fileEnvironment().isEmpty());
    }

    private List<String> arguments(DesktopApplicationShortcut shortcut, Path launcher, java.util.Map<String, String> environment) throws Exception {
        assumeTrue(!System.getProperty("os.name").startsWith("Windows"));
        String shell = System.getenv("PREFIX") == null ? "/bin/sh" : System.getenv("PREFIX") + "/bin/sh";
        Path mock = Files.writeString(launcher, "#!" + shell + "\n" + FixtureCommand.PRINT_ARGUMENTS + "\n");
        assertTrue(mock.toFile().setExecutable(true));
        var builder = new ProcessBuilder(shell, "-c", DesktopExecTemplate.expandArguments(shortcut.exec,
                DesktopLaunchArguments.empty(), "Linux", "", ""));
        builder.environment().keySet().removeIf(name -> name.startsWith("MAGICDESK_"));
        builder.environment().put("PATH", launcher.getParent() + ":" + System.getenv("PATH"));
        builder.environment().put("DISPLAY", ":37");
        builder.environment().put("XAUTHORITY", "/private/auth ' file");
        builder.environment().put("MAGICDESK_X11_RUNTIME", "/private/runtime ' dir");
        builder.environment().put("MAGICDESK_WAYLAND_RUNTIME", "/private/wayland ' dir");
        builder.environment().put("WAYLAND_DISPLAY", "wayland-0");
        builder.environment().put("MAGICDESK_GUEST_FILES_HELPER", "/apk/helper");
        builder.environment().put("MAGICDESK_GUEST_FILES_SOCKET", "channel");
        builder.environment().put("MAGICDESK_GUEST_FILES_TOKEN", "secret");
        builder.environment().put("MAGICDESK_APPEARANCE_HELPER", "/apk/settings");
        builder.environment().put("MAGICDESK_APPEARANCE_SOCKET", "appearance");
        builder.environment().put("MAGICDESK_APPEARANCE_TOKEN", "preference-secret");
        builder.environment().putAll(environment);
        return FixtureCommand.arguments(FixtureCommand.output(builder, 0, 5000));
    }
}
