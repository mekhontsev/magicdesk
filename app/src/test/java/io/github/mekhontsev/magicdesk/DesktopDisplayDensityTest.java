package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

public final class DesktopDisplayDensityTest {
    @Test public void phoneDesktopStartsAtItsDensityAndCloseRestoresThePhone() throws Exception {
        verify("""
                DesktopRuntimeBridge.local = true;
                DesktopDisplayDensity.refresh();
                DesktopDisplayDensity.synchronize();
                check(current == 316, "Desktop would start at the phone density");
                check(writes.equals(List.of(316)), "startup reapplied the override");
                check(pending.previous() == 0, "lost the phone density");
                DesktopRuntimeBridge.local = false;
                DesktopDisplayDensity.synchronize();
                check(current == 0 && pending == null, "closing did not restore the phone density");
                """);
    }

    @Test public void densityControlsApplyAgainAfterARefusedChange() throws Exception {
        verify("""
                DesktopRuntimeBridge.local = true;
                DesktopDisplayDensity.synchronize();
                current = 400;
                DesktopDisplayDensity.refresh();
                check(writes.equals(List.of(316)), "a refresh replaced the user's density");
                preferred = 340;
                DesktopDisplayDensity.requestChange();
                check(current == 340 && pending.previous() == 400, "an explicit choice was not applied");
                preferred = 0;
                DesktopDisplayDensity.requestChange();
                check(current == 400 && pending == null, "System did not return to the user's density");
                """);
    }

    @Test public void otherDesktopsLeaveTheBuiltInScreenAlone() throws Exception {
        verify("""
                DesktopRuntimeBridge.local = false;
                DesktopDisplayDensity.refresh();
                DesktopDisplayDensity.synchronize();
                check(writes.isEmpty() && reads == 0, "an external Desktop touched the phone density");
                """);
    }

    @Test public void failedStartIsReportedToTheCallerAndRetried() throws Exception {
        verify("""
                DesktopRuntimeBridge.local = true;
                failWrite = true;
                try { DesktopDisplayDensity.synchronize(); throw new AssertionError("failed density passed"); }
                catch (IOException expected) {
                    check("density denied".equals(expected.getCause().getMessage()), "wrong failure");
                }
                check(errors == 1, "denied density write was not reported");
                check(DesktopDisplayDensity.sInstance.mStatus.startsWith("error="), "failure presented as success");
                check(pending != null, "lost write-ahead recovery journal");
                failWrite = false;
                DesktopDisplayDensity.refresh();
                check(current == 316 && writes.equals(List.of(316)), "refresh did not retry the failed density");
                check(errors == 1, "a successful retry was reported as a failure");
                DesktopRuntimeBridge.local = false;
                DesktopDisplayDensity.synchronize();
                check(current == 0 && pending == null, "closing did not restore the phone density");
                """);
    }

    @Test public void failedRestoreFailsTheCloseAndARetryRestores() throws Exception {
        verify("""
                DesktopRuntimeBridge.local = true;
                DesktopDisplayDensity.synchronize();
                DesktopRuntimeBridge.local = false;
                failWrite = true;
                try { DesktopDisplayDensity.synchronize(); throw new AssertionError("failed restore passed"); }
                catch (IOException expected) {}
                check(current == 316 && pending != null, "failed restore dropped its journal");
                failWrite = false;
                DesktopDisplayDensity.refresh();
                check(current == 0 && pending == null, "refresh did not retry the restore");
                DesktopDisplayDensity.synchronize();
                check(writes.equals(List.of(316, 0)), "restore repeated after it succeeded");
                """);
    }

    @Test public void phoneDensityChangesOnlyAfterAnExplicitChoice() throws Exception {
        final String profile = RuntimeSourceFixture.methods("DisplayProfileController", "builtInDesktopDpi", "initialDpi");
        assertTrue(profile.contains("profile.dpiExplicit ? profile.dpi : DesktopPreferences.SYSTEM_DESKTOP_DPI"));
        assertTrue(profile.contains("display.getDisplayId() == Display.DEFAULT_DISPLAY"));
        assertFalse("the recommendation is offered, not applied by default",
                profile.contains("recommendedBuiltInDpi"));
        assertTrue(RuntimeSourceFixture.methods("DisplayProfileController", "getRecommendedDpi")
                .contains("recommendedBuiltInDpi"));
    }

    @Test public void timeoutAndUiThreadDoNotWaitForDensity() throws Exception {
        verify("""
                DesktopRuntimeBridge.local = true;
                TaskCommandQueue.drain = false;
                try { DesktopDisplayDensity.synchronize(); throw new AssertionError("unacknowledged synchronization passed"); }
                catch (IOException expected) {
                    check(expected.getCause() instanceof TimeoutException, "wrong timeout result");
                }
                TaskCommandQueue.drain = true;
                TaskCommandQueue.execute(() -> {});
                check(writes.isEmpty(), "timed-out operation applied a late density");
                Looper.ui = true;
                try { DesktopDisplayDensity.synchronize(); throw new AssertionError("UI thread accepted"); }
                catch (IllegalStateException expected) {}
                """);
    }

    @Test public void sessionStartAndCloseSynchronizeAroundHome() throws Exception {
        final String start = Files.readString(Path.of(RuntimeSourceFixture.MAIN + "DesktopSessionController.java"));
        assertTrue(start.indexOf("DesktopRuntimeBridge.noteDesktopTarget(")
                < start.indexOf("DesktopDisplayDensity.synchronize();"));
        assertTrue(start.indexOf("DesktopDisplayDensity.synchronize();")
                < start.indexOf("DesktopHomeRoleLease.activate("));
        final String close = RuntimeSourceFixture.methods("DesktopSessionTransitionCoordinator", "finishDesktopSessionClose");
        assertTrue(close.indexOf("closeDesktopSessionAndWait(") < close.indexOf("DesktopDisplayDensity.synchronize();"));
        assertTrue(close.indexOf("if (target.isDefaultWorkspace())") < close.indexOf("DesktopDisplayDensity.synchronize();"));
        assertTrue(close.indexOf("DesktopDisplayDensity.synchronize();")
                < close.indexOf("DesktopHomeRoleLease.presentRestoredHome("));
        assertTrue(Files.readString(Path.of(RuntimeSourceFixture.MAIN + "MagicDeskApplication.java"))
                .contains("DesktopDisplayDensity.initialize(this);"));
        assertTrue(RuntimeSourceFixture.methods("MagicDeskRuntimeService", "handleDesktopOwnershipRefreshed")
                .contains("DesktopDisplayDensity.refresh();"));
    }

    @Test public void builtInDensityControlsUseTheSessionOwner() throws Exception {
        final String controller = RuntimeSourceFixture.methods("DisplayDensityController", "apply", "reset", "ensurePreferred");
        assertTrue(controller.contains("DesktopDisplayDensity.requestChange();"));
        assertTrue(controller.contains("if (mApplyStarted || displayId <= 0)"));
        assertFalse(Files.readString(Path.of(RuntimeSourceFixture.MAIN + "DisplayDensityController.java"))
                .contains("-d 0"));
    }

    private static void verify(String body) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static int current, preferred = 316, reads, errors;
                static DesktopDensitySession.Override pending;
                static List<Integer> writes = new ArrayList<>();
                static boolean failWrite;
                static class DesktopRuntimeBridge {
                    static boolean local;
                    static boolean isLocalDesktopActiveOrStarting() { return local; }
                }
                static class DisplayProfileController {
                    static int builtInDesktopDpi(Object context) { return preferred; }
                }
                static class ShellAccess {
                    static boolean isReady() { return true; }
                    static String usefulMessage(Throwable error) { return error.getMessage(); }
                }
                static class CompatibilityDiagnostics {
                    static void record(String code, String label, String status, Throwable error) { errors++; }
                }
                static class Looper {
                    static final Object MAIN = new Object();
                    static boolean ui;
                    static Object myLooper() { return ui ? MAIN : null; }
                    static Object getMainLooper() { return MAIN; }
                }
                static class ExternalDisplayController { static final long START_TIMEOUT_MS = 5; }
                static class TaskCommandQueue {
                    static boolean drain = true;
                    static ArrayDeque<Runnable> queue = new ArrayDeque<>();
                    static void execute(Runnable operation) {
                        queue.add(operation);
                        if (drain) while (!queue.isEmpty()) queue.remove().run();
                    }
                }
                static class DesktopDisplayDensity {
                    static DesktopDisplayDensity sInstance = new DesktopDisplayDensity();
                    final Object mContext = new Object();
                    String mStatus = "idle";
                    final DesktopDensitySession mSession = new DesktopDensitySession(
                        new DesktopDensitySession.Access() {
                            public int read() { reads++; return current; }
                            public void write(int dpi) throws IOException {
                                if (failWrite) throw new IOException("density denied");
                                writes.add(dpi);
                                current = dpi;
                            }
                        }, new DesktopDensitySession.Storage() {
                            public DesktopDensitySession.Override read() { return pending; }
                            public void write(DesktopDensitySession.Override value) { pending = value; }
                        });
                """ + RuntimeSourceFixture.methods("DesktopDisplayDensity", "refresh", "requestChange", "synchronize",
                        "reconcile", "run", "reconcileReporting")
                + "}\npublic static void verify() throws Exception {" + body + "}\n",
                "DesktopDensitySession");
    }
}
