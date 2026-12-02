package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

public final class ShellStartupPolicyTest {
    @Test public void policyLimitsEitherRootTransportWithoutElevatingShell() {
        final var root = new RuntimeLimits.Values(RuntimeLimits.Access.ROOT, true, true);
        final var shell = RuntimeLimits.DEFAULT;
        final var app = new RuntimeLimits.Values(RuntimeLimits.Access.APP_ONLY, true, true);
        assertEquals(0, root.targetUid(0));
        assertEquals(2000, root.targetUid(2000));
        assertEquals(2000, shell.targetUid(0));
        assertEquals(2000, shell.targetUid(2000));
        root.verifyServiceUid(0);
        root.verifyServiceUid(2000);
        shell.verifyServiceUid(2000);
        org.junit.Assert.assertThrows(SecurityException.class, () -> shell.verifyServiceUid(0));
        for (int uid : new int[]{0, 2000}) {
            org.junit.Assert.assertThrows(SecurityException.class, () -> app.targetUid(uid));
            org.junit.Assert.assertThrows(SecurityException.class, () -> app.verifyServiceUid(uid));
        }
        for (var policy : new RuntimeLimits.Values[]{root, shell, app}) {
            for (int uid : new int[]{-1, 1000, 10001}) {
                org.junit.Assert.assertThrows(SecurityException.class, () -> policy.targetUid(uid));
                org.junit.Assert.assertThrows(SecurityException.class, () -> policy.verifyServiceUid(uid));
            }
        }
    }

    @Test public void bootstrapMustReportOnePositivePid() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("ShellProcessLauncher", "parsePid") + """
                public static void verify() throws Exception {
                    check(parsePid("notice\\nMAGICDESK_PID=1234\\n") == 1234, "valid PID not parsed");
                    for (String output : new String[]{"", "1234", "MAGICDESK_PID=", "MAGICDESK_PID=0",
                            "MAGICDESK_PID=-1", "MAGICDESK_PID=x", "MAGICDESK_PID=999999999999",
                            "MAGICDESK_PID=12\\nMAGICDESK_PID=13"}) {
                        try { parsePid(output); throw new AssertionError("invalid PID accepted: " + output); }
                        catch (IOException expected) { }
                    }
                }
                """);
    }

    @Test public void adbCommandReportsTheLauncherPidAndRejectsMalformedReceipts() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("ShellServiceStartup", "adbCommand", "adbScript")
                + "static class ShellCommandLine {" + RuntimeSourceFixture.methods("ShellCommandLine", "quote") + "}\n"
                + """
                public static void verify() throws Exception {
                    final Path directory = Files.createTempDirectory("adb-startup-test-");
                    final Path adb = directory.resolve("adb");
                    final Path content = directory.resolve("content");
                    final Path launcher = directory.resolve("launcher 'path'");
                    final List<Path> scripts = List.of(adb, content, launcher);
                    try {
                        Files.writeString(adb, "#!/bin/sh\\n[ \\"$1\\" = shell ] && exec sh -c \\"$2\\"\\n");
                        Files.writeString(content, "#!/bin/sh\\nprintf '%s\\\\n' \\"$@\\"\\n");
                        Files.writeString(launcher, "#!/bin/sh\\nprintf '%s\\\\n' \\"$RECEIPT\\"\\n");
                        for (Path script : scripts) {
                            check(script.toFile().setExecutable(true), "fixture executable");
                        }
                        checkReceipts(directory, launcher);
                    } finally {
                        for (Path script : scripts) Files.deleteIfExists(script);
                        Files.delete(directory);
                    }
                }
                static void checkReceipts(Path directory, Path launcher) throws Exception {
                    final String script = adbScript(ShellCommandLine.quote(launcher.toAbsolutePath().toString()),
                            "example.privileged-service", "one-time-token", 10);
                    checkReceipts(directory, script);
                    checkReceipts(directory, adbCommand(script));
                }
                static void checkReceipts(Path directory, String command) throws Exception {
                    for (String receipt : List.of("MAGICDESK_PID=1234", "invalid", "MAGICDESK_PID=", "MAGICDESK_PID=12x",
                            "MAGICDESK_PID=12\\nMAGICDESK_PID=13")) {
                        final ProcessBuilder proc = new ProcessBuilder("sh", "-c", command);
                        proc.environment().put("PATH", directory + ":" + proc.environment().get("PATH"));
                        proc.environment().put("RECEIPT", receipt);
                        final Process child = proc.start();
                        // EVENT_WAIT: the generated command must report or reject the receipt then exit.
                        check(child.waitFor(5, TimeUnit.SECONDS), "startup command did not exit");
                        final String output = new String(child.getInputStream().readAllBytes());
                        if (receipt.equals("MAGICDESK_PID=1234")) {
                            check(child.exitValue() == 0, "valid receipt rejected");
                            check(output.lines().toList().equals(List.of("call", "--user", "10", "--uri",
                                    "content://example.privileged-service", "--method", "adb-confirm", "--arg",
                                    "one-time-token", "--extra", "pid:i:1234")), output);
                        } else {
                            check(child.exitValue() != 0 && output.isEmpty(), "malformed receipt confirmed");
                        }
                    }
                }
                """);
    }

    @Test public void wirelessAdbRequiresSixAsciiDigitsAndPreservesLeadingZeroes() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("WirelessAdbBootstrap", "validCode") + """
                public static void verify() {
                    check(validCode("012345"), "leading zero rejected");
                    for (String code : new String[]{null, "", "12345", "1234567", "123 45", "１２３４５６"}) {
                        check(!validCode(code), "invalid pairing code accepted");
                    }
                }
                """);
    }

    @Test public void wirelessAdbAcceptsTheContentResultAfterMergedDiagnostics() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("WirelessAdbBootstrap", "confirmed") + """
                public static void verify() {
                    check(confirmed(java.util.List.of("Result: Bundle[{}]")), "plain result rejected");
                    check(confirmed(java.util.List.of("WARNING: linker: unused DT entry", "Result: Bundle[{}]")),
                            "result after stderr diagnostics rejected");
                    check(!confirmed(java.util.List.of()), "empty output accepted");
                    check(!confirmed(java.util.List.of("Error: java.lang.SecurityException")), "failure accepted");
                }
                """);
    }

    @Test public void onlyShellCanConfirmThePendingAdbCommandPid() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.methods("ShellProcessLauncher", "confirmAdbPid") + """
                enum ShellBackend { ADB, ROOT }
                enum Service { COMMAND, UPDATE }
                record Launcher(ShellBackend mBackend) { }
                static class SystemClock {
                    static long now;
                    static long uptimeMillis() { return now; }
                }
                static class Pending {
                    final Launcher launcher;
                    final Service service;
                    final long deadline = 120000;
                    int mExpectedPid;
                    boolean mClosed;
                    Pending(ShellBackend backend, Service service) {
                        launcher = new Launcher(backend);
                        this.service = service;
                    }
                """ + RuntimeSourceFixture.methods("ShellProcessLauncher", "confirmPid") + """
                }
                static final Map<String, Pending> PENDING = new HashMap<>(Map.of(
                        "current", new Pending(ShellBackend.ADB, Service.COMMAND),
                        "expired", new Pending(ShellBackend.ADB, Service.COMMAND),
                        "updater", new Pending(ShellBackend.ADB, Service.UPDATE),
                        "root", new Pending(ShellBackend.ROOT, Service.COMMAND)));
                public static void verify() {
                    for (String token : List.of("unknown", "updater", "root")) {
                        try { confirmAdbPid(token, 24, 2000); throw new AssertionError("wrong startup accepted"); }
                        catch (SecurityException expected) { }
                    }
                    for (int uid : new int[]{0, 10000}) {
                        try { confirmAdbPid("current", 24, uid); throw new AssertionError("wrong UID accepted"); }
                        catch (SecurityException expected) { }
                    }
                    try { confirmAdbPid("current", 0, 2000); throw new AssertionError("invalid PID accepted"); }
                    catch (SecurityException expected) { }
                    check(PENDING.get("current").mExpectedPid == 0, "foreign caller changed PID");
                    confirmAdbPid("current", 24, 2000);
                    try { confirmAdbPid("current", 25, 2000); throw new AssertionError("second PID accepted"); }
                    catch (SecurityException expected) { }
                    check(PENDING.get("current").mExpectedPid == 24, "ADB launcher PID was not preserved");
                    SystemClock.now = 120000;
                    try { confirmAdbPid("expired", 24, 2000); throw new AssertionError("expired startup accepted"); }
                    catch (SecurityException expected) { }
                }
                """);
    }

    @Test public void shizukuApiHasOneOwner() throws Exception {
        try (var sources = Files.walk(Path.of(RuntimeSourceFixture.MAIN))) {
            final var owners = sources.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> {
                        try { return Files.readString(path).contains("import rikka.shizuku.Shizuku;"); }
                        catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
                    }).map(path -> path.getFileName().toString()).toList();
            assertEquals(java.util.List.of("ShizukuServiceLauncher.java"), owners);
        }
    }

    @Test public void standaloneStartupHasNoDesktopOwnerAndAuthenticatesItsCaller() throws Exception {
        final String process = Files.readString(Path.of(RuntimeSourceFixture.MAIN + "ShellServiceProcess.java"));
        assertTrue(process.indexOf("ShellServiceStartup.verifyIdentity(") < process.indexOf("Looper.prepareMainLooper("));
        assertTrue(process.contains("Binder.getCallingUid() != mClientUid"));
        assertTrue(process.contains("owner.linkToDeath(destroy::run, 0)"));
        assertFalse(process.contains("DesktopRuntime"));
        final String provider = Files.readString(Path.of(RuntimeSourceFixture.MAIN + "ShellServiceProvider.java"));
        assertTrue(provider.contains("Binder.getCallingPid()"));
        assertTrue(provider.contains("Binder.getCallingUid()"));
        final String manifest = Files.readString(Path.of("src/main/AndroidManifest.xml"));
        assertTrue(manifest.contains("android:name=\".ShellServiceProvider\""));
        assertTrue(manifest.contains("android:permission=\"android.permission.INTERACT_ACROSS_USERS_FULL\""));
    }
}
