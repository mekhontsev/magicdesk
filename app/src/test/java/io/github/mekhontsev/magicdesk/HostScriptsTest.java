package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class HostScriptsTest {
    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    private Path shell;

    @Before
    public void requirePosixHost() {
        // These are POSIX host scripts, not Android device tests.
        assumeTrue(!System.getProperty("os.name").startsWith("Windows"));
        final String prefix = System.getenv("PREFIX");
        shell = prefix == null ? Path.of("/bin/sh") : Path.of(prefix, "bin", "sh");
        assertTrue(Files.isExecutable(shell));
    }

    @Test
    public void smokeReportsSuccessForPassAndWarningsOnly() throws Exception {
        assertEquals(0, smoke("PASS").exitCode);
        assertEquals(0, smoke("WARN").exitCode);
    }

    @Test
    public void smokeRejectsFailedCancelledAndUnknownOutcomes() throws Exception {
        assertEquals(1, smoke("FAIL").exitCode);
        assertEquals(1, smoke("CANCELLED").exitCode);
        assertEquals(1, smoke("UNKNOWN").exitCode);
    }

    @Test
    public void nextVersionRejectsMalformedAndOutOfRangeCodesWithoutWriting() throws Exception {
        for (final String code : List.of("0", "0194", "-1", "194\ninvalid",
                "2147483648", "999999999999999999999999999999999")) {
            final Path project = versionProject();
            final Path properties = project.resolve("gradle.properties");
            final String original = Files.readString(properties);
            final var result = nextVersion(project, code);
            assertEquals(result.output, 2, result.exitCode);
            assertEquals(original, Files.readString(properties));
        }
    }

    @Test
    public void nextVersionAcceptsPositiveIntAndPreservesUnrelatedProperties() throws Exception {
        for (final String code : List.of("194", "2147483647")) {
            final Path project = versionProject();
            final var result = nextVersion(project, code);
            assertEquals(result.output, 0, result.exitCode);
            assertEquals("# retained\nmagicDeskVersionName=1.9.4\n"
                            + "magicDeskVersionCode=" + code + "\nandroid.useAndroidX=true\n",
                    Files.readString(project.resolve("gradle.properties")));
        }
    }

    @Test
    public void nextVersionRejectsMainWithoutWriting() throws Exception {
        final Path project = versionProject();
        git(project, "symbolic-ref", "HEAD", "refs/heads/main");
        final Path properties = project.resolve("gradle.properties");
        final String original = Files.readString(properties);
        final var result = nextVersion(project, "194");
        assertEquals(result.output, 1, result.exitCode);
        assertTrue(result.output.contains("on develop, not main"));
        assertEquals(original, Files.readString(properties));
    }

    @Test
    public void nativeVerifierRunsEveryFixtureAndCleansTemporaryOutput() throws Exception {
        assumeTrue("Linux".equals(System.getProperty("os.name")));
        final var fixture = nativeVerifierFixture();
        final var result = nativeVerifier(fixture, "", false);
        assertEquals(result.output, 0, result.exitCode);
        final var expected = new ArrayList<>(List.of(
                "magicdesk_bus_response_test:cwd",
                "magicdesk_pty_working_directory_test:cwd",
                "magicdesk_pty_peer_output_test:cwd",
                "magicdesk_pipe_shell_test:cwd",
                "magicdesk_web_relay_test:cwd",
                "magicdesk_process_signal_test:cwd",
                "magicdesk_screenrecord_test:cwd",
                "magicdesk_pty_lifecycle_test:pressure",
                "magicdesk_pty_lifecycle_test:fragmented",
                "magicdesk_pty_lifecycle_test:metadata",
                "magicdesk_pty_lifecycle_test:hup",
                "magicdesk_pty_lifecycle_test:signal",
                "magicdesk_pty_lifecycle_test:oversized",
                "magicdesk_pty_lifecycle_test:jobs",
                "magicdesk_pty_lifecycle_test:jobs-signal"));
        expected.add("magicdesk_virtual_mouse_test:cwd");
        expected.add("magicdesk_virtual_mouse_setup_test:cwd");
        expected.add("magicdesk_guest_files_test:cwd");
        expected.add("magicdesk_hosted_keycodes_test:cwd");
        expected.add("magicdesk_android_window_test:cwd");
        expected.add("x11_window_icon_test:cwd");
        expected.add("x11_density_settings_test:cwd");
        expected.add("x11_command_fifo_test:cwd");
        expected.add("hosted_graphics_test:--software");
        expected.add("hosted_fd_stream_test:cwd");
        expected.add("hosted_window_size_test:cwd");
        assertEquals(expected, Files.readAllLines(fixture.log));
        assertTrue(result.output.contains("Native host fixtures verified."));
        assertEmptyDirectory(fixture.output);
    }

    @Test
    public void nativeVerifierPropagatesCompileAndFixtureFailuresAndCleansOutput() throws Exception {
        assumeTrue("Linux".equals(System.getProperty("os.name")));
        final var compileFailure = nativeVerifierFixture();
        final var compileResult = nativeVerifier(compileFailure, "", true);
        assertEquals(compileResult.output, 17, compileResult.exitCode);
        assertTrue(!Files.exists(compileFailure.log));
        assertEmptyDirectory(compileFailure.output);

        final var testFailure = nativeVerifierFixture();
        final var testResult = nativeVerifier(testFailure, "fragmented", false);
        assertEquals(testResult.output, 9, testResult.exitCode);
        assertLastRun(testFailure, "magicdesk_pty_lifecycle_test:fragmented");
        assertTrue(!testResult.output.contains("Native host fixtures verified."));
        assertEmptyDirectory(testFailure.output);

        final var inputFailure = nativeVerifierFixture();
        final var inputResult = nativeVerifier(inputFailure, "magicdesk_virtual_mouse_test", false);
        assertEquals(inputResult.output, 9, inputResult.exitCode);
        assertLastRun(inputFailure, "magicdesk_virtual_mouse_test:cwd");
        assertEmptyDirectory(inputFailure.output);

        final var iconFailure = nativeVerifierFixture();
        final var iconResult = nativeVerifier(iconFailure, "x11_window_icon_test", false);
        assertEquals(iconResult.output, 9, iconResult.exitCode);
        assertLastRun(iconFailure, "x11_window_icon_test:cwd");
        assertEmptyDirectory(iconFailure.output);

        final var densityFailure = nativeVerifierFixture();
        final var densityResult = nativeVerifier(densityFailure, "x11_density_settings_test", false);
        assertEquals(densityResult.output, 9, densityResult.exitCode);
        assertLastRun(densityFailure, "x11_density_settings_test:cwd");
        assertEmptyDirectory(densityFailure.output);
    }

    private static void assertLastRun(NativeVerifierFixture fixture, String expected) throws Exception {
        var runs = Files.readAllLines(fixture.log);
        assertEquals(expected, runs.get(runs.size() - 1));
    }

    @Test
    public void nativeVerifierPropagatesX11Failures() throws Exception {
        assumeTrue("Linux".equals(System.getProperty("os.name")));
        final var fixture = nativeVerifierFixture();
        Files.writeString(fixture.project.resolve("vendor/magicdesk-x11/scripts/verify-native.sh"), "exit 23\n");
        final var result = nativeVerifier(fixture, "", false);
        assertEquals(result.output, 23, result.exitCode);
        assertTrue(!Files.exists(fixture.log));
        assertEmptyDirectory(fixture.output);
    }

    private NativeVerifierFixture nativeVerifierFixture() throws Exception {
        final Path project = temporary.newFolder().toPath().resolve("project with spaces");
        Files.createDirectories(project.resolve("scripts"));
        Files.createDirectories(project.resolve("vendor/magicdesk-x11/scripts"));
        Files.writeString(project.resolve("vendor/magicdesk-x11/scripts/verify-native.sh"), "exit 0\n");
        Files.copy(Path.of("..", "scripts", "verify-native.sh"),
                project.resolve("scripts/verify-native.sh"));
        Files.createDirectories(project.resolve("native"));
        for (String name : List.of("embed-guest-session.cmake", "magicdesk_guest_session.sh"))
            Files.copy(Path.of("..", "native", name), project.resolve("native/" + name));
        final Path compiler = project.resolve("fake cc");
        Files.writeString(compiler, "#!" + shell + "\n"
                + "if [ \"$NATIVE_COMPILE_FAIL\" = true ]; then exit 17; fi\n"
                + "output=\n"
                + "while [ \"$#\" -gt 0 ]; do\n"
                + "  if [ \"$1\" = -o ]; then shift; output=$1; fi\n"
                + "  shift\n"
                + "done\n"
                + "test -n \"$output\" || exit 18\n"
                + "printf '#!%s\\n' \"$NATIVE_TEST_SHELL\" > \"$output\"\n"
                + "printf '%s\\n' 'printf \"%s:%s\\n\" \"${0##*/}\" \"${1:-cwd}\" >> \"$NATIVE_RUN_LOG\"' "
                + "'if [ \"${1:-cwd}\" = \"$NATIVE_FAIL_MODE\" ] || [ \"${0##*/}\" = \"$NATIVE_FAIL_MODE\" ]; then exit 9; fi' >> \"$output\"\n"
                + "chmod +x \"$output\"\n");
        assertTrue(compiler.toFile().setExecutable(true));
        Path pkgConfig = project.resolve("pkg-config");
        Files.writeString(pkgConfig, "#!" + shell + "\n[ \"$*\" = '--cflags --libs dbus-1' ]\n");
        assertTrue(pkgConfig.toFile().setExecutable(true));
        return new NativeVerifierFixture(project, compiler,
                Files.createDirectory(project.resolve("temporary output")),
                project.resolve("runs.log"));
    }

    private BoundedProcessRunner.Result nativeVerifier(final NativeVerifierFixture fixture,
            final String failedMode, final boolean compileFailure) throws Exception {
        final var builder = new ProcessBuilder(shell.toString(),
                fixture.project.resolve("scripts/verify-native.sh").toString())
                .redirectErrorStream(true);
        builder.environment().putAll(Map.of(
                "PATH", fixture.project + ":" + builder.environment().get("PATH"),
                "CC", fixture.compiler.toString(), "TMPDIR", fixture.output.toString(),
                "NATIVE_RUN_LOG", fixture.log.toString(),
                "NATIVE_FAIL_MODE", failedMode, "NATIVE_TEST_SHELL", shell.toString(),
                "NATIVE_COMPILE_FAIL", Boolean.toString(compileFailure)));
        return BoundedProcessRunner.run(builder.start(), 3_000L, 8_192);
    }

    private static void assertEmptyDirectory(final Path directory) throws Exception {
        try (var entries = Files.list(directory)) {
            assertEquals(0, entries.count());
        }
    }

    private record NativeVerifierFixture(Path project, Path compiler, Path output, Path log) {
    }

    private Path versionProject() throws Exception {
        final Path project = temporary.newFolder().toPath();
        Files.createDirectory(project.resolve("scripts"));
        for (String name : List.of("start-next-version.sh", "verify-version.py"))
            Files.copy(Path.of("..", "scripts", name), project.resolve("scripts").resolve(name));
        Files.writeString(project.resolve("gradle.properties"),
                "# retained\nmagicDeskVersionName=1.9.3\n"
                        + "magicDeskVersionCode=193\nandroid.useAndroidX=true\n");
        git(project, "init", "--quiet", "--initial-branch=develop");
        return project;
    }

    private static void git(final Path project, final String... arguments) throws Exception {
        final var command = new ArrayList<>(List.of("git", "-C", project.toString()));
        command.addAll(List.of(arguments));
        final var result = BoundedProcessRunner.run(
                new ProcessBuilder(command).redirectErrorStream(true).start(), 3_000L, 8_192);
        assertEquals(result.output, 0, result.exitCode);
    }

    private BoundedProcessRunner.Result nextVersion(final Path project, final String code)
            throws Exception {
        return BoundedProcessRunner.run(new ProcessBuilder(shell.toString(),
                project.resolve("scripts/start-next-version.sh").toString(),
                "1.9.4", code).redirectErrorStream(true).start(), 3_000L, 8_192);
    }

    private BoundedProcessRunner.Result smoke(final String outcome) throws Exception {
        final Path adb = temporary.newFile().toPath();
        Files.writeString(adb, "#!" + shell + "\n"
                + "case \"$*\" in\n"
                + "  *' cat '*) printf '%s\\n' \"$TEST_RESULT\" ;;\n"
                + "esac\n");
        assertTrue(adb.toFile().setExecutable(true));
        final String state = switch (outcome) {
            case "PASS" -> "passed";
            case "WARN" -> "warnings";
            default -> outcome.toLowerCase(java.util.Locale.ROOT);
        };
        final String result = new org.json.JSONObject().put("available", true)
                .put("completedAtMillis", 1).put("outcome", state)
                .put("report", "Outcome: " + outcome).toString();
        return run("smoke-simulated-display.sh",
                Map.of("ADB", adb.toString(), "TEST_RESULT", result));
    }

    private BoundedProcessRunner.Result run(
            final String name, final Map<String, String> environment,
            final String... arguments) throws Exception {
        final var command = new ArrayList<>(List.of(shell.toString(),
                Path.of("..", "scripts", name).toString()));
        command.addAll(List.of(arguments));
        final var builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().putAll(environment);
        return BoundedProcessRunner.run(builder.start(), 3_000L, 8_192);
    }
}
