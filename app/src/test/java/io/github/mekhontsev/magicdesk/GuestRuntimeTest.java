package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeFalse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class GuestRuntimeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void printLibraryNeedsNoAndroidRuntimeAndUsesExecutorHome() throws Exception {
        Path home = temporary.newFolder().toPath();
        var fake = Files.writeString(home.resolve("libshroot_cli.so"),
                "#!/bin/sh\nif [ \"$1\" = --library ]; then echo \"$2\"; else echo \"$SHROOT_LIBRARY\"; fi\n");
        assertTrue(fake.toFile().setExecutable(true));
        for (List<String> args : List.of(List.of("--print-library"),
                List.of("--library", "custom path", "--print-library"))) {
            var command = new java.util.ArrayList<>(List.of("sh", "-c", GuestRuntimeCommand.BODY, "shroot"));
            command.addAll(args);
            var builder = new ProcessBuilder(command).redirectErrorStream(true);
            builder.environment().remove("SHROOT_LIBRARY");
            builder.environment().remove("MAGICDESK_COMMAND_APK");
            builder.environment().put("MAGICDESK_GUEST_LIBRARIES", home.toString());
            builder.environment().put("HOME", home.toString());
            String output = FixtureCommand.output(builder, 0, 5000);
            assertEquals((args.size() == 1 ? home.resolve("linux").toString() : "custom path") + "\n", output);
        }
        assertFalse(Files.exists(home.resolve("linux")));
    }

    @Test public void hostLaunchNeedsNeitherGuestPreparationNorCommandBridge() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path cli = Files.writeString(root.resolve("libshroot_cli.so"), """
                #!/bin/sh
                printf '%s\\n' "$@"
                test -z "${MAGICDESK_EXEC_ROOT+x}" || exit 1
                exit 42
                """);
        assertTrue(cli.toFile().setExecutable(true));
        for (var args : List.of(List.of("exec", "--host", "./a program", "--help", "", "a ' b"),
                List.of("exec", "--host=full", "./a program", "--help", "", "a ' b"),
                List.of("--runtime", "/runtime path", "exec", "--host=full", "--", "-program", "--host"),
                List.of("--runtime", "/runtime path", "exec", "--host", "--", "-program", "--host=full"))) {
            var command = new java.util.ArrayList<>(List.of("sh", "-c", GuestRuntimeCommand.BODY, "shroot"));
            command.addAll(args);
            var builder = new ProcessBuilder(command).redirectErrorStream(true);
            builder.environment().remove("MAGICDESK_COMMAND_APK");
            builder.environment().remove("MAGICDESK_COMMAND_BRIDGE");
            builder.environment().put(NativeShell.EXEC_ROOT, "/private");
            builder.environment().put("MAGICDESK_GUEST_LIBRARIES", root.toString());
            builder.environment().put("HOME", root.toString());
            assertEquals(String.join("\n", args) + "\n", FixtureCommand.output(builder, 42, 5000));
        }
        assertFalse(Files.exists(root.resolve("linux")));
    }

    @Test public void portableCommandsReachNativeCliWithoutRequotingOrKernelProbe() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path prepare = Files.writeString(root.resolve("prepare"),
                "#!/bin/sh\nprintf 'md_guest=$BUNDLE\\nmd_commands=$BUNDLE\\n'\n");
        Path cli = Files.writeString(root.resolve("libshroot_cli.so"),
                "#!/bin/sh\nprintf '%s\\n' \"$SHROOT_LIBRARY\" \"$@\"; exit 37\n");
        Path bridge = Files.writeString(root.resolve("bridge"), "#!/bin/sh\nshift 2; exec \"$@\"\n");
        assertTrue(bridge.toFile().setExecutable(true));
        Files.createSymbolicLink(root.resolve("libshroot_guest_run.so"), cli);
        assertTrue(prepare.toFile().setExecutable(true));
        assertTrue(cli.toFile().setExecutable(true));
        var script = GuestRuntimeCommand.BODY.replace("/system/bin/app_process", prepare.toString());
        for (var args : List.of(List.of("--help"), List.of("exec", "--help"), List.of("resolve", "work"),
                List.of("rootfs-formats"), List.of("list"), List.of("inspect", "./a b"),
                List.of("install", "https://example.invalid/a", "--rootfs", "--name", "a", "--sha256", "ff",
                        "--ca-file", "--dns", "--replace-resolver", "nameserver ::1\n"),
                List.of("dns", "--print", "system"), List.of("install", "ref", "--name", "work", "--dns", "system"),
                List.of("--runtime", "/runtime", "--library", "custom dir", "list"),
                List.of("--runtime", "/runtime", "login", "work"), List.of("exec", "work", "--", "/bin/true"),
                List.of("run", "./a b"), List.of("--store", "/prepared", "--", "/bin/true"),
                List.of("image", "login", "/instance with spaces", "--user", "1000:1000", "--"),
                List.of("image", "exec", "/instance 'one'", "--", "/bin/echo", "--store", "two words"))) {
            var command = new java.util.ArrayList<>(List.of("sh", "-c", script, "shroot"));
            command.addAll(args);
            var pb = new ProcessBuilder(command);
            pb.environment().keySet().removeIf(k -> k.startsWith("MAGICDESK_"));
            pb.environment().put("HOME", root.toString());
            pb.environment().put("MAGICDESK_COMMAND_BRIDGE", bridge.toString());
            pb.environment().putAll(java.util.Map.of("BUNDLE", root.toString(), "MAGICDESK_GUEST_LIBRARIES", "/lib",
                    "SHROOT_LIBRARY", "/selected", "MAGICDESK_COMMAND_APK", "/apk", "MAGICDESK_RUNTIME", "/runtime"));
            var expected = args.get(0).equals("image") ? args.subList(1, args.size()) : args;
            assertEquals("/selected\n" + String.join("\n", expected) + "\n", FixtureCommand.output(pb, 37, 5000));
        }
    }

    @Test public void helperAdmissionUsesNativeNamesButMaintenanceAlwaysTakesAPath() throws Exception {
        var library = temporary.newFolder("library root").toPath();
        String store = library.resolve("instances/work path").toString();
        var lookups = new java.util.ArrayList<List<String>>();
        GuestEnvironmentLibrary.Images images = args -> {
            lookups.add(List.of(args));
            return store + "\n";
        };
        for (String operation : List.of("inspect", "exec", "login", "run", "list", "restore", "prepare"))
            assertNull(GuestImageTool.exclusiveStore(library.toString(), operation, "work", images));
        for (String operation : List.of("backup", "resolver", "remove", "maintain")) {
            assertNull(GuestImageTool.exclusiveStore(null, operation, "--help", images));
            assertEquals(store, GuestImageTool.exclusiveStore(null, operation, store, images));
        }
        assertEquals(Path.of(".").toRealPath().toString(),
                GuestImageTool.exclusiveStore(null, "maintain", ".", images));
        assertTrue(lookups.isEmpty());
        for (String operation : List.of("backup", "resolver", "remove")) {
            assertEquals(store, GuestImageTool.exclusiveStore(library.toString(), operation, "work", images));
            assertEquals(List.of("--library", library.toString(), "path", "work"), lookups.remove(0));
        }
        assertThrows(IOException.class, () -> GuestImageTool.exclusiveStore(null, "backup", "work", args -> ""));
    }

    @Test public void imageCompatibilityIsLimitedToPublishedShortcutForms() throws Exception {
        for (var args : List.of(List.of("image"), List.of("image", "login"), List.of("image", "run", "/store"),
                List.of("image", "exec", "alias"), List.of("image", "login", "./relative"),
                List.of("image", "exec:/invalid"), List.of("image", "remove", "/store"))) {
            var command = new java.util.ArrayList<>(List.of("sh", "-c", GuestRuntimeCommand.BODY, "shroot"));
            command.addAll(args);
            var pb = new ProcessBuilder(command).redirectErrorStream(true);
            pb.environment().put("MAGICDESK_GUEST_LIBRARIES", "/unused");
            assertTrue(FixtureCommand.output(pb, 125, 5000).contains("absolute/instance"));
        }
    }

    @Test public void launchPlanKeepsHostAndGuestPathsAndArgumentsSeparate() {
        var plan = new GuestLaunchPlan(new GuestEnvironment("/host/a ' b", "/home/shell", ""),
                "/guest/c d", List.of("/bin/sh", "-c", "echo '$HOME'"));
        assertEquals(List.of("shroot", "--store", "/host/a ' b", "--home", "/home/shell",
                "--cwd", "/guest/c d", "--", "/bin/sh", "-c", "echo '$HOME'"), plan.arguments());
        GuestLaunchPlan.requireIdentity(2000);
        GuestLaunchPlan.requireIdentity(0);
        for (int uid : List.of(10000, 19999, 110000, 119999)) GuestLaunchPlan.requireIdentity(uid);
        for (int uid : List.of(1000, 9999, 20000, 99000, -1))
            assertThrows(IllegalStateException.class, () -> GuestLaunchPlan.requireIdentity(uid));
    }

    @Test public void bootPrefersShrootKitAndOnlyFallsBackForAnOlderInstallation() throws Exception {
        var dir = temporary.newFolder().toPath();
        var cli = Files.writeString(dir.resolve("shroot"), """
                #!/bin/sh
                while [ "$1" != -- ]; do shift; done
                shift
                exec "$@"
                """);
        assertTrue(cli.toFile().setExecutable(true));
        var plan = new GuestLaunchPlan(new GuestEnvironment("/store", "", "", true), "/test dir",
                List.of("/bin/echo", "one two"));
        var invocation = plan.invocation(GuestLaunchPlan.Cli.STANDALONE, "", true);
        var pb = new ProcessBuilder("sh", "-ec", invocation).redirectErrorStream(true);
        pb.environment().put("PATH", dir + ":" + System.getenv("PATH"));
        assertTrue(FixtureCommand.output(pb, 1, 5000).contains("--resume"));

        var old = Files.writeString(dir.resolve("magicdesk-init"), "#!/bin/sh\necho 'no session support'\n");
        assertTrue(old.toFile().setExecutable(true));
        assertTrue(FixtureCommand.output(pb, 1, 5000).contains("--resume"));
        String args = "printf '%s\\n' \"$1\" \"$3\" \"$4\" \"$5\"\n";
        Files.writeString(old, "#!/bin/sh\nif [ \"$1\" = --help ]; then echo --session; exit; fi\necho legacy\n" + args);
        String passed = "--session\n/test dir\n/bin/echo\none two\n";
        assertEquals("legacy\n" + passed, FixtureCommand.output(pb, 0, 5000));

        var current = Files.writeString(dir.resolve("shrootkit-init"), "#!/bin/sh\necho current\n" + args + "exit 23\n");
        assertTrue(current.toFile().setExecutable(true));
        assertEquals("current\n" + passed, FixtureCommand.output(pb, 23, 5000));
    }

    @Test public void accountLookupDoesNotClaimNetworkOrSessionResources() {
        var plan = new GuestLaunchPlan(new GuestEnvironment("/store", "", "alice", true), "/work",
                List.of("/bin/sh"), true, new GuestNetworkProfile(GuestNetworkProfile.Mode.BRIDGE,
                        List.of("127.0.0.1:8000:80/tcp"), List.of()));
        var invocation = plan.invocation(GuestLaunchPlan.Cli.MAGICDESK, " --env HELPER=once", true);
        int launch = invocation.indexOf("exec \"$MAGICDESK_ANDROID_SHELL\"");
        assertTrue(launch > 0);
        String probe = invocation.substring(0, launch);
        assertTrue(probe.contains("--user 'alice' --network none --cwd /"));
        for (String resource : List.of("--magicdesk", "127.0.0.1:8000:80/tcp", "HELPER=once", "/work")) {
            assertFalse(probe.contains(resource));
            assertTrue(invocation.substring(launch).contains(resource));
        }
    }

    @Test public void rejectsIncompleteAndAmbiguousPlans() {
        for (String invalid : List.of("", "relative", "/", "/a\0b"))
            assertThrows(IllegalArgumentException.class, () -> new GuestEnvironment(invalid, "/tmp", ""));
        var environment = new GuestEnvironment("/guest/store", "/tmp", "");
        assertThrows(IllegalArgumentException.class, () -> new GuestLaunchPlan(environment, "relative", List.of("/bin/sh")));
        assertThrows(IllegalArgumentException.class, () -> new GuestLaunchPlan(environment, "/", List.of("sh")));
        assertThrows(IllegalArgumentException.class, () -> new GuestLaunchPlan(environment, "/", List.of("/bin/sh", "\0")));
    }

    @Test public void commandAccessIsExplicitAndClientHasNoPersistedAuthority() throws Exception {
        var environment = new GuestEnvironment("/store", "", "", true);
        assertFalse(new GuestLaunchPlan(environment, "", List.of()).arguments().contains("--magicdesk"));
        assertTrue(new GuestLaunchPlan(environment, "", List.of(), true).arguments().contains("--magicdesk"));
        Path source = source(), root = temporary.newFolder().toPath();
        Path bundle = GuestRuntimeArtifacts.prepare(source, root);
        assertEquals(Files.readString(source.resolve("libmagicdesk_command_client.so")),
                Files.readString(bundle.resolve("commands/magicdesk")));
        assertFalse(Files.exists(bundle.resolve("commands/token")));
        assertFalse(Files.exists(bundle.resolve("libmagicdesk_command_client.so")));
    }

    @Test public void guestUserIsAnExplicitLaunchArgumentNotAnExecutorSwitch() {
        var plan = new GuestLaunchPlan(new GuestEnvironment("/store", "/tmp", " 1000:200 "),
                "/", List.of("/bin/sh"));
        assertEquals(List.of("shroot", "--store", "/store", "--home", "/tmp",
                "--cwd", "/", "--user", "1000:200", "--", "/bin/sh"), plan.arguments());
        for (String invalid : List.of("root:bad:group", "-1", "root;id", "root:", "root\nother"))
            assertThrows(IllegalArgumentException.class, () -> new GuestEnvironment("/store", "/tmp", invalid));
    }

    private Path source() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path source = temporary.newFolder().toPath();
        for (String name : GuestRuntimeArtifacts.FILES) {
            Path file = Files.writeString(source.resolve(name), "original " + name);
            assertTrue(file.toFile().setExecutable(true));
        }
        return source;
    }

    @Test public void updatingArtifactsNeverReplacesAnActiveVersion() throws Exception {
        Path source = source(), root = temporary.newFolder().toPath();
        Path first = GuestRuntimeArtifacts.prepare(source, root);
        assertEquals(first, GuestRuntimeArtifacts.prepare(source, root));
        Files.writeString(source.resolve(GuestRuntimeArtifacts.FILES.get(0)), "replacement");
        Path second = GuestRuntimeArtifacts.prepare(source, root);
        assertNotEquals(first, second);
        assertTrue(Files.readString(first.resolve(GuestRuntimeArtifacts.FILES.get(0))).startsWith("original "));
        assertEquals("replacement", Files.readString(second.resolve(GuestRuntimeArtifacts.FILES.get(0))));
    }

    @Test public void concurrentPreparationPublishesOneCompleteBundle() throws Exception {
        Path source = source(), root = temporary.newFolder().toPath();
        var executor = Executors.newFixedThreadPool(4);
        try {
            var tasks = java.util.stream.IntStream.range(0, 8)
                    .mapToObj(i -> (java.util.concurrent.Callable<Path>) () -> GuestRuntimeArtifacts.prepare(source, root)).toList();
            var results = executor.invokeAll(tasks);
            Path target = results.get(0).get();
            for (var result : results) assertEquals(target, result.get());
            try (var paths = Files.list(root)) { assertEquals(1, paths.count()); }
        } finally { executor.shutdownNow(); }
    }

    @Test public void corruptBundleIsRejectedWithoutRepairingItUnderRunningProcesses() throws Exception {
        Path source = source(), root = temporary.newFolder().toPath();
        Path target = GuestRuntimeArtifacts.prepare(source, root);
        Path file = target.resolve(GuestRuntimeArtifacts.FILES.get(0));
        assertTrue(file.toFile().setWritable(true));
        Files.writeString(file, "modified");
        assertThrows(IOException.class, () -> GuestRuntimeArtifacts.prepare(source, root));
        assertEquals("modified", Files.readString(file));
    }

    @Test public void rejectsSymlinksAndMissingArtifacts() throws Exception {
        Path source = source(), root = temporary.newFolder().toPath();
        Path file = source.resolve(GuestRuntimeArtifacts.FILES.get(0));
        Files.delete(file);
        assertThrows(IOException.class, () -> GuestRuntimeArtifacts.prepare(source, root));
        Files.createSymbolicLink(file, source.resolve(GuestRuntimeArtifacts.FILES.get(1)));
        assertThrows(IOException.class, () -> GuestRuntimeArtifacts.prepare(source, root));
    }

    @Test public void preparesLargeDebugHelpersButBoundsArtifactSize() throws Exception {
        Path source = source(), root = temporary.newFolder().toPath();
        Path helper = source.resolve("libshroot_guest_image.so");
        try (var file = new java.io.RandomAccessFile(helper.toFile(), "rw")) {
            file.setLength(17 * 1024 * 1024);
        }
        Path bundle = GuestRuntimeArtifacts.prepare(source, root);
        assertEquals(Files.size(helper), Files.size(bundle.resolve(helper.getFileName())));
        assertEquals(bundle, GuestRuntimeArtifacts.prepare(source, root));
        try (var file = new java.io.RandomAccessFile(helper.toFile(), "rw")) {
            file.setLength((long) GuestRuntimeArtifacts.MAX_ARTIFACT_BYTES + 1);
        }
        assertTrue(assertThrows(IOException.class, () -> GuestRuntimeArtifacts.prepare(source, root))
                .getMessage().contains("exceeds"));
        try (var paths = Files.list(root)) { assertEquals(1, paths.count()); }
    }

    @Test public void preparationDoesNotConsumeInheritedGraphicsConnection() {
        assertTrue(GuestRuntimeCommand.BODY.contains("md_prepared=$(CLASSPATH="));
        assertTrue(GuestRuntimeCommand.BODY.contains("md_launch \"$md_guest/libshroot_guest_run.so\" \"$@\""));
        assertTrue(GuestRuntimeCommand.BODY.contains("--shroot \"$md_commands\" \"$@\""));
        assertFalse(GuestRuntimeCommand.BODY.contains("exec /system/bin/app_process"));
        assertTrue(GuestRuntimeArtifacts.FILES.contains("libshroot_guest_supervisor.so"));
        assertFalse(GuestRuntimeCommand.BODY.contains("--libc-registry"));
        assertFalse(GuestRuntimeCommand.BODY.contains("SHROOT_LIBC"));
        assertFalse(GuestRuntimeCommand.BODY.contains("SHROOT_MACHINE_ENTRY"));
    }

    @Test public void appIdentityStagesOnlyGuestCommands() throws Exception {
        Path source = source(), root = temporary.newFolder().toPath();
        Path commands = GuestRuntimeArtifacts.commands(source, root);
        assertEquals(commands, GuestRuntimeArtifacts.commands(source, root));
        assertEquals(Files.readString(source.resolve("libmagicdesk_command_client.so")),
                Files.readString(commands.resolve("magicdesk")));
        try (var files = Files.list(commands.getParent())) {
            assertEquals(List.of(commands), files.toList());
        }
        assertEquals(source, GuestRuntimeArtifacts.packaged(source));
    }

    @Test public void imageToolIsStagedWithItsRunnerButOnlyExecutionProbesKernel() {
        assertTrue(GuestRuntimeArtifacts.FILES.contains("libshroot_guest_image.so"));
        String script = GuestRuntimeCommand.BODY;
        assertTrue(script.contains("md_cli \"$@\""));
    }

    @Test public void graphicalConnectionBelongsToRecipeNotIdentityOrFileEnvironment() {
        assertTrue(GraphicalConnectionMode.AUTO.namedEndpoint(0, 10001));
        assertTrue(GraphicalConnectionMode.AUTO.namedEndpoint(10001, 10001));
        assertFalse(GraphicalConnectionMode.AUTO.namedEndpoint(2000, 10001));
        assertFalse(GraphicalConnectionMode.INHERITED.namedEndpoint(0, 10001));
        assertFalse(GraphicalConnectionMode.INHERITED.namedEndpoint(2000, 10001));
        assertFalse(GraphicalConnectionMode.ROUTED.namedEndpoint(2000, 10001));
        assertFalse(GraphicalConnectionMode.ROUTED.namedEndpoint(0, 10001));
        assertEquals(GraphicalConnectionMode.ROUTED, GraphicalConnectionMode.parse("routed"));
        for (var protocol : GraphicalProtocol.values())
            assertEquals(GraphicalConnectionMode.ROUTED, new GraphicalLaunchOptions(
                    protocol, false, "", "", "", GraphicalConnectionMode.ROUTED).connectionMode());
        assertThrows(IllegalArgumentException.class, () -> new GraphicalLaunchOptions(
                GraphicalProtocol.X11, false, "", "", "", GraphicalConnectionMode.INHERITED));
        assertNull(DesktopEntryFile.parse("[Desktop Entry]\nType=Application\nName=Invalid\nExec=app\n"
                + "X-MagicDesk-GraphicsConnection=inherited\n"));
    }

    @Test public void routedInvocationPreservesLiteralGuestArgumentsAndDynamicEndpoint() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path tools = temporary.newFolder().toPath();
        Path stub = Files.writeString(tools.resolve("shroot"), "#!/bin/sh\nprintf '%s\\n' \"$@\"\n");
        assertTrue(stub.toFile().setExecutable(true));
        var plan = new GuestLaunchPlan(new GuestEnvironment("/host/a ' b", "/home/shell", ""), "/guest dir",
                List.of("/bin/sh", "-c", "echo '$HOME'"));
        for (var protocol : GraphicalProtocol.values()) {
            var builder = new ProcessBuilder("sh", "-c", GuestGraphicalConnection.invocation(plan, protocol));
            builder.environment().put("PATH", tools + ":" + System.getenv("PATH"));
            builder.environment().put("MAGICDESK_GRAPHICS_ENDPOINT", "opaque ' endpoint");
            builder.environment().put("DISPLAY", ":37");
            builder.environment().put("MAGICDESK_TOOLS", tools.toString());
            builder.environment().put("MAGICDESK_ANDROID_SHELL", "sh");
            String[] arguments = FixtureCommand.output(builder, 0, 5000).split("\n");
            var expected = new java.util.ArrayList<>(plan.launcherArguments().subList(1, plan.launcherArguments().size()));
            String source = protocol == GraphicalProtocol.X11 ? "/tmp/.X11-unix/X37" : GuestGraphicalConnection.WAYLAND_PATH;
            expected.addAll(List.of(protocol == GraphicalProtocol.X11 ? "--socket-resource-path" : "--socket-path", source, "opaque ' endpoint"));
            if (protocol == GraphicalProtocol.X11) expected.addAll(List.of("--socket-resource-abstract", source, "opaque ' endpoint"));
            expected.add("--"); expected.addAll(plan.command());
            assertEquals(expected, List.of(arguments));
        }
    }

    @Test public void graphicalHelpersAreAttachedReadOnlyInTheClientLaunchItself() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path tools = temporary.newFolder().toPath();
        Path log = tools.resolve("calls");
        Path stub = Files.writeString(tools.resolve("shroot"),
                "#!/bin/sh\n" + VenusEnvironment.arguments()
                + "{ printf 'CALL\\n'; printf '%s\\n' \"$@\"; } >> \"$LOG\"\nprintf '1000:1001'");
        assertTrue(stub.toFile().setExecutable(true));
        for (var protocol : GraphicalProtocol.values()) for (boolean boot : List.of(false, true))
                for (boolean desktop : List.of(false, true)) for (boolean venus : List.of(false, true)) {
            Files.deleteIfExists(log);
            var plan = GuestGraphicalConnection.plan(new GuestEnvironment("/store", "", "", true),
                    "/", "application", protocol);
            var builder = new ProcessBuilder("sh", "-c", GuestGraphicalConnection.managedInvocation(
                    plan, protocol, desktop, boot));
            builder.environment().putAll(java.util.Map.of("LOG", log.toString(), "DISPLAY", ":1",
                    "MAGICDESK_GRAPHICS_ENDPOINT", "endpoint", "MAGICDESK_GUEST_LIBRARIES", "/host/with 'space",
                    "MAGICDESK_TOOLS", tools.toString(), "MAGICDESK_ANDROID_SHELL", "sh",
                    "MAGICDESK_GUEST_FILES_SOCKET", "files-socket", "MAGICDESK_GUEST_FILES_TOKEN", "files-token"));
            if (venus) {
                builder.environment().put(VenusEnvironment.ENDPOINT, "venus");
                builder.environment().put("md_venus", "/profile");
            }
            FixtureCommand.output(builder, 0, 5000);
            var calls = Files.readString(log).split("CALL\n");
            assertEquals(boot ? 3 : 2, calls.length);
            if (boot) {
                assertTrue(calls[1].contains("id -u"));
                assertFalse(calls[1].contains("--exit-with-command"));
                assertFalse(calls[1].contains("mkdir") || calls[1].contains("--bind"));
                assertTrue(calls[2].contains("\n1000:1001\n"));
            }
            String client = calls[calls.length - 1];
            assertEquals(desktop, client.contains("\n--exit-with-command\n"));
            assertTrue(client.contains("--bind-ro-create\n/host/with 'space\n/etc/magicdesk-helpers\n"));
            assertEquals(1, client.lines().filter(line -> line.startsWith("/host/with 'space")).count());
            assertEquals(venus, client.contains("MAGICDESK_SHROOT_VENUS=1"));
            assertTrue(client.contains("MAGICDESK_GUEST_FILES_TOKEN=files-token"));
            assertTrue(client.contains("\napplication\n"));
        }
    }

    @Test public void desktopCommandInheritsTheAndroidLauncherFromItsSession() throws Exception {
        Path bin = temporary.newFolder().toPath();
        Path client = Files.createFile(bin.resolve("magicdesk-android"));
        assertTrue(client.toFile().setExecutable(true));
        for (var protocol : GraphicalProtocol.values()) {
            var plan = GuestGraphicalConnection.plan(new GuestEnvironment("/store", "/root", ""),
                    "/root", "command -v magicdesk-android", protocol);
            List<String> args = plan.command();
            var shell = args.subList(args.indexOf("--") + 1, args.size());
            assertEquals(List.of("/bin/sh", "-c", "command -v magicdesk-android"), shell);
            var builder = new ProcessBuilder("sh", shell.get(1), shell.get(2));
            builder.environment().put("PATH", bin + ":" + System.getenv("PATH"));
            assertEquals(client.toString(), FixtureCommand.output(builder, 0, 5000).trim());
        }
    }

    @Test public void applicationSessionsRunThroughTheAppearanceHelperWithForwardedPreferences() throws Exception {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        var identity = new GuestEnvironment("/store", "/root", "");
        var application = GuestGraphicalConnection.plan(identity, "/root", "application", GraphicalProtocol.X11, true);
        int helper = application.command().indexOf(GuestGraphicalConnection.SETTINGS_HELPER);
        // The helper runs inside the session bus that the guest files helper starts.
        assertTrue(helper > application.command().indexOf("--session"));
        assertEquals(List.of(GuestGraphicalConnection.SETTINGS_HELPER, "--", "/bin/sh", "-c", "application"),
                application.command().subList(helper, application.command().size()));
        assertFalse(GuestGraphicalConnection.plan(identity, "/root", "desktop", GraphicalProtocol.X11, false)
                .command().contains(GuestGraphicalConnection.SETTINGS_HELPER));
        Path tools = temporary.newFolder().toPath();
        Path stub = Files.writeString(tools.resolve("shroot"), "#!/bin/sh\nprintf '%s\\n' \"$@\"\n");
        assertTrue(stub.toFile().setExecutable(true));
        for (String endpoint : List.of("appearance-endpoint", "")) {
            var builder = new ProcessBuilder("sh", "-c",
                    GuestGraphicalConnection.managedInvocation(application, GraphicalProtocol.X11, false, false));
            builder.environment().put("PATH", tools + ":" + System.getenv("PATH"));
            builder.environment().put("MAGICDESK_GRAPHICS_ENDPOINT", "endpoint");
            builder.environment().put("DISPLAY", ":3");
            builder.environment().put("MAGICDESK_GUEST_LIBRARIES", "/host/helpers");
            builder.environment().put("MAGICDESK_TOOLS", tools.toString());
            builder.environment().put("MAGICDESK_ANDROID_SHELL", "sh");
            builder.environment().put("MAGICDESK_GUEST_FILES_SOCKET", "files-socket");
            builder.environment().put("MAGICDESK_GUEST_FILES_TOKEN", "files-token");
            builder.environment().remove("MAGICDESK_APPEARANCE_SOCKET");
            builder.environment().remove("MAGICDESK_APPEARANCE_TOKEN");
            if (!endpoint.isEmpty()) {
                builder.environment().put("MAGICDESK_APPEARANCE_SOCKET", endpoint);
                builder.environment().put("MAGICDESK_APPEARANCE_TOKEN", "preference-token");
            }
            var process = builder.start();
            String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0, process.waitFor());
            assertTrue(output, output.contains("--env\nMAGICDESK_APPEARANCE_SOCKET=" + endpoint + "\n"));
            assertTrue(output, output.contains("--env\nMAGICDESK_APPEARANCE_TOKEN="
                    + (endpoint.isEmpty() ? "" : "preference-token") + "\n"));
        }
    }
}
