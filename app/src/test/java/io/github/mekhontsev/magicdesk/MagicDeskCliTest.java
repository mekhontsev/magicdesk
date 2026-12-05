package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.Test;

public final class MagicDeskCliTest {
    private String stdout;
    private String stderr;
    private String name;
    private JSONObject arguments;
    private final AtomicInteger calls = new AtomicInteger();

    private int run(String input, MagicDeskCli.Executor executor, String... args) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final ByteArrayOutputStream err = new ByteArrayOutputStream();
        final int status = MagicDeskCli.run(args, new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out), new PrintStream(err), (command, object) -> {
                    calls.incrementAndGet(); name = command; arguments = object;
                    return executor.execute(command, object);
                });
        stdout = out.toString(StandardCharsets.UTF_8);
        stderr = err.toString(StandardCharsets.UTF_8);
        return status;
    }

    private int run(String... args) {
        return run("", (name, arguments) -> DesktopAutomationResult.success("done", arguments).toJson(), args);
    }

    @Test public void helpNeedsNeitherServerNorTermux() {
        assertEquals(0, run("--help"));
        assertTrue(stdout.contains("get_state"));
        assertTrue(stdout.contains("terminal.open"));
        assertTrue(stdout.contains("download"));
        assertEquals(0, calls.get());
    }

    @Test public void localDownloadHelpAndErrorsNeverUseTheCommandChannel() {
        assertEquals(0, run("download", "--help"));
        assertTrue(stdout.contains("--sha256"));
        assertEquals(2, run("download", "file:///etc/passwd", "output"));
        assertTrue(stderr.contains("HTTP(S)"));
        assertEquals(0, calls.get());
    }

    @Test public void localDownloadUsesNeitherArgumentInputNorCommandChannel() throws Exception {
        final var directory = java.nio.file.Files.createTempDirectory("magicdesk-download-cli");
        final var target = directory.resolve("downloaded");
        final var worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var server = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(5_000);
            final var response = worker.submit(() -> {
                try (var socket = server.accept()) {
                    socket.setSoTimeout(5_000);
                    var reader = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    for (String line; (line = reader.readLine()) != null && !line.isEmpty();) { }
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 3\r\nConnection: close\r\n\r\nnew"
                            .getBytes(StandardCharsets.UTF_8));
                }
                return null;
            });
            var out = new ByteArrayOutputStream();
            var err = new ByteArrayOutputStream();
            assertEquals(0, MagicDeskCli.run(new String[]{"download", "http://127.0.0.1:" + server.getLocalPort() + "/file", target.toString()},
                    new java.io.InputStream() {
                        @Override public int read() { throw new AssertionError("argument input read"); }
                    }, new PrintStream(out), new PrintStream(err),
                    (name, args) -> { throw new AssertionError("command channel used"); }));
            // EVENT_WAIT: fixture response completion; timeout fails the test.
            response.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("new", java.nio.file.Files.readString(target));
            assertEquals(0, out.size());
            assertTrue(err.toString().contains("Saved 3 bytes"));
        } finally {
            worker.shutdownNow();
            java.nio.file.Files.deleteIfExists(target);
            java.nio.file.Files.delete(directory);
        }
    }

    @Test public void graphicalCommandsUseTheSameGeneratedInterface() throws Exception {
        assertEquals(0, run("graphics.start", "--protocol", "wayland", "--backend", "termux", "--name", "GTK"));
        assertEquals("graphics.start", name);
        assertEquals("wayland", arguments.getString("protocol"));
        assertEquals(0, run("graphics.open_window", "--sessionId", "wayland-test", "--windowId", "7",
                "--placement", "display", "--displayId", "0"));
        assertEquals(7, arguments.getInt("windowId"));
        assertEquals(0, arguments.getInt("displayId"));
    }

    @Test public void fieldOutputNeedsNoExternalJsonParserAndPreservesText() {
        assertEquals(0, run("list_tasks", "--query", "first\nsecond", "--field", "data.query"));
        assertEquals("first\nsecond" + System.lineSeparator(), stdout);
        assertEquals(0, run("list_tasks", "--args", "{\"query\":\"plain\"}", "--field", "data.query"));
        assertEquals("plain" + System.lineSeparator(), stdout);
        assertEquals(0, run("list_tasks", "--limit", "3", "--field", "data"));
        assertTrue(stdout.contains("\"limit\":3"));
    }

    @Test public void invalidFieldSyntaxNeverExecutesAndMissingFieldsNeverReplay() {
        for (String field : new String[]{"", "data..text", "data.text;exit", ".data", "data."}) {
            assertEquals(2, run("get_state", "--field", field));
        }
        assertEquals(2, run("get_state", "--field", "data", "--dry-run"));
        assertEquals(2, run("get_state", "--field", "data", "--field", "data"));
        assertEquals(0, calls.get());
        assertEquals(1, run("get_state", "--field", "data.missing"));
        assertEquals(1, calls.get());
        assertTrue(stdout.isEmpty());
        assertTrue(stderr.contains("result field is absent"));
    }

    @Test public void fieldModeKeepsFailureDetailsOnStderr() throws Exception {
        assertEquals(1, run("", (name, args) -> DesktopAutomationResult.failure(
                DesktopAutomationErrorCode.ACTION_FAILED, "failed", false).toJson(),
                "get_state", "--field", "data"));
        assertEquals(1, calls.get());
        assertTrue(stdout.isEmpty());
        assertEquals(DesktopAutomationErrorCode.ACTION_FAILED,
                new JSONObject(stderr).getJSONObject("error").getString("code"));
    }

    @Test public void everyCommandHasGeneratedHelpAndSchema() throws Exception {
        final var catalog = AutomationCommandCatalog.create();
        for (int i = 0; i < catalog.length(); i++) {
            final String command = catalog.getJSONObject(i).getString("name");
            assertEquals(command, 0, run(command, "--help"));
            assertTrue(stdout.contains(command));
            assertEquals(command, 0, run(command, "--schema"));
            assertEquals(command, new JSONObject(stdout).getString("name"));
        }
        assertEquals(0, calls.get());
    }

    @Test public void parsesPrimitiveOptionsWithoutChangingTheirNames() {
        assertEquals(0, run("list_tasks", "--displayId", "0", "--query=a b", "--limit", "10"));
        assertEquals("list_tasks", name);
        assertEquals(0, arguments.optInt("displayId"));
        assertEquals("a b", arguments.optString("query"));
        assertEquals(10, arguments.optInt("limit"));
    }

    @Test public void viewerUsesBuiltinOptionsAndTaskCloseWithoutSpecialCliCommands() {
        assertEquals(0, run("open_builtin", "--builtin", "display_viewer", "--placement", "display",
                "--displayId", "11", "--viewer", "{\"sourceDisplayId\":12,\"mode\":\"output\",\"immersive\":true}"));
        assertEquals("open_builtin", name);
        assertEquals(11, arguments.optInt("displayId"));
        assertEquals(12, arguments.optJSONObject("viewer").optInt("sourceDisplayId"));
        assertEquals("output", arguments.optJSONObject("viewer").optString("mode"));
        assertTrue(arguments.optJSONObject("viewer").optBoolean("immersive"));
        assertEquals(0, run("close_task", "--taskId", "123"));
        assertEquals("close_task", name);
        assertEquals(123, arguments.optInt("taskId"));
        assertEquals(2, calls.get());
    }

    @Test public void booleansCanBeBareOrExplicit() {
        assertEquals(0, run("get_self_test", "--includeReport"));
        assertTrue(arguments.optBoolean("includeReport"));
        assertEquals(0, run("get_self_test", "--includeReport=false"));
        assertFalse(arguments.optBoolean("includeReport"));
        assertEquals(0, run("get_self_test", "--includeReport", "false"));
        assertFalse(arguments.optBoolean("includeReport"));
    }

    @Test public void parsesNestedJsonWithoutFlattening() {
        assertEquals(0, run("wait_for_state", "--condition", "task_bounds", "--taskId", "4",
                "--bounds", "{\"left\":0,\"top\":1,\"right\":80,\"bottom\":90}"));
        assertEquals(90, arguments.optJSONObject("bounds").optInt("bottom"));
    }

    @Test public void entireObjectCanComeFromStdin() {
        assertEquals(0, run("{\"query\":\"hello\",\"limit\":3}",
                (name, args) -> DesktopAutomationResult.success("done", args).toJson(),
                "list_tasks", "--args", "-"));
        assertEquals("hello", arguments.optString("query"));
    }

    @Test public void dryRunNeverExecutesAnAction() throws Exception {
        assertEquals(0, run("close_desktop", "--dry-run"));
        assertEquals("close_desktop", new JSONObject(stdout).getString("name"));
        assertEquals(0, calls.get());
    }

    @Test public void invalidStructuredAndAmbiguousArgumentsDoNotReachTheExecutor() {
        assertEquals(2, run("sample_pixels", "--points", "[{\"x\":0,\"y\":\"1\"}]", "--dry-run"));
        assertEquals(2, run("open_file", "--path", "/dummy", "--uri", "content://unused"));
        assertEquals(0, calls.get());
    }

    @Test public void malformedOrAmbiguousArgumentsAreRejected() {
        for (String[] args : new String[][] {
                {"nonexistent"}, {"get_state", "--unknown", "1"},
                {"list_tasks", "--limit", "not-a-number"}, {"list_tasks", "--limit", "1.5"},
                {"list_tasks", "--query"}, {"list_tasks", "--query", "a", "--query", "b"},
                {"list_tasks", "--args", "{}", "--limit", "1"},
                {"list_tasks", "--args", "{} garbage"}, {"wait_for_state"},
                {"wait_for_state", "--condition", "not-a-condition"},
                {"get_self_test", "--includeReport", "1"}}) {
            assertEquals(java.util.Arrays.toString(args), 2, run(args));
            assertTrue(stdout.isEmpty());
            assertFalse(stderr.isEmpty());
        }
        assertEquals(0, calls.get());
    }

    @Test public void completeOperationFailureIsPreserved() throws Exception {
        assertEquals(1, run("", (name, args) -> DesktopAutomationResult.failure(
                DesktopAutomationErrorCode.HOST_UNAVAILABLE, "service missing", false).toJson(), "get_state"));
        assertEquals(DesktopAutomationErrorCode.HOST_UNAVAILABLE,
                new JSONObject(stdout).getJSONObject("error").getString("code"));
        assertTrue(stderr.isEmpty());
        assertEquals(1, calls.get());
    }

    @Test public void transportFailureIsNotRetried() {
        assertEquals(3, run("", (name, args) -> { throw new java.io.EOFException("connection lost"); }, "close_desktop"));
        assertEquals(1, calls.get());
        assertTrue(stdout.isEmpty());
        assertTrue(stderr.contains("outcome is unknown"));
    }

    @Test public void malformedReplyIsATransportFailureNotAnArgumentError() {
        assertEquals(3, run("", (name, args) -> new JSONObject(), "get_state"));
        assertEquals(1, calls.get());
        assertTrue(stdout.isEmpty());
        assertFalse(stderr.isEmpty());
    }

    @Test public void argumentFileReadFailureDoesNotExecute() throws Exception {
        final var directory = java.nio.file.Files.createTempDirectory("magicdesk-cli-test");
        try {
            assertEquals(2, run("get_state", "--args", "@" + directory.resolve("missing.json")));
            assertEquals(0, calls.get());
            assertTrue(stdout.isEmpty());
            assertFalse(stderr.isEmpty());
        } finally { java.nio.file.Files.delete(directory); }
    }

    @Test public void entireObjectCanComeFromAFile() throws Exception {
        final var file = java.nio.file.Files.createTempFile("magicdesk-cli-test", ".json");
        try {
            java.nio.file.Files.writeString(file, "{\"limit\":3}");
            assertEquals(0, run("list_tasks", "--args", "@" + file));
            assertEquals(3, arguments.optInt("limit"));
        } finally { java.nio.file.Files.delete(file); }
    }

    @Test public void unmatchedWaitRemainsAnUnmatchedWait() throws Exception {
        assertEquals(0, run("", (name, args) -> DesktopAutomationResult.success("wait expired",
                        new JSONObject().put("matched", false).put("waitExpired", true)).toJson(),
                "wait_for_state", "--condition", "desktop_active"));
        assertFalse(new JSONObject(stdout).getJSONObject("data").getBoolean("matched"));
    }

    @Test public void protocolRoundTripsAndRejectsOversizedFrames() throws Exception {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        AutomationCommandWire.write(out, new JSONObject().put("text", "a\nb"), 100);
        assertEquals("a\nb", AutomationCommandWire.read(new ByteArrayInputStream(out.toByteArray()), 100).getString("text"));
        out.reset();
        new DataOutputStream(out).writeInt(Integer.MAX_VALUE);
        assertThrows(java.io.IOException.class,
                () -> AutomationCommandWire.read(new ByteArrayInputStream(out.toByteArray()), 100));
    }

    @Test public void installedWrapperRequiresOnlyAndroid() {
        assertTrue(CommandShellEnvironment.BODY.contains("exec /system/bin/app_process"));
        assertTrue(CommandShellEnvironment.BODY.contains("\"$@\""));
        assertFalse(CommandShellEnvironment.BODY.contains("python"));
        assertFalse(CommandShellEnvironment.BODY.contains("com.termux"));
        assertFalse(CommandShellEnvironment.BODY.contains("su "));
    }
}
