package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

public final class DesktopSelfTestPreparationTest {
    @Test public void wirelessDiscoveryObservesRegistrationAndEventsDuringAProbe() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Activity {
                    boolean isFinishing() { return false; }
                    boolean isDestroyed() { return false; }
                }
                static class DisplayManager {
                    interface DisplayListener {
                        void onDisplayAdded(int id); void onDisplayChanged(int id); void onDisplayRemoved(int id);
                    }
                    DisplayListener listener;
                    void registerDisplayListener(DisplayListener l, Main h) { listener=l; }
                    DisplayManager getSystemService(Class<?> type) { return this; }
                }
                static class Main {
                    ArrayDeque<Runnable> callbacks=new ArrayDeque<>();
                    void post(Runnable r) { callbacks.add(r); }
                }
                static final Main MAIN=new Main();
                static class Thread {
                    static ArrayDeque<Runnable> workers=new ArrayDeque<>();
                    Runnable run; Thread(Runnable r,String name) { run=r; } void start() { workers.add(run); }
                }
                static class ExternalDisplayController {
                    static int wireless; static int findWirelessDisplayId() throws IOException { return wireless; }
                }
                static class PlatformDrivers {
                    static int pickers;
                    static PlatformDrivers current() { return new PlatformDrivers(); }
                    PlatformDrivers projection() { return this; }
                    boolean openWirelessConnectionUi(Activity a) { pickers++; return true; }
                }
                static class DesktopSelfTestRunState { static void stage(long id,String stage,String message) {} }
                final DisplayManager mContext=new DisplayManager(); DisplayManager mDisplayManager;
                DisplayManager.DisplayListener mWirelessListener;
                final Activity activity=new Activity();
                java.lang.ref.WeakReference<Activity> mActivity=new java.lang.ref.WeakReference<>(activity);
                boolean mWirelessProbePending, mWirelessProbeDirty, mWirelessPickerRequested, active=true;
                long mRunId=41; int selected;
                boolean preparing() { return active; }
                void finishPreparation(boolean cancelled,String detail) { throw new AssertionError(detail); }
                void showWireless(int id) { selected=id; active=false; }
                """ + RuntimeSourceFixture.methods("DesktopSelfTestLauncher", "awaitWireless", "probeWireless") + """
                void sample(int id) {
                    check(Thread.workers.size()==1,"expected one pending display query");
                    ExternalDisplayController.wireless=id;
                    Thread.workers.remove().run();
                    check(MAIN.callbacks.size()==1,"expected one result");
                }
                public static void verify() {
                    var f=new Fixture(); f.awaitWireless();
                    check(f.mContext.listener!=null,"callback not registered");
                    f.sample(7); MAIN.callbacks.remove().run();
                    check(f.selected==7,"connection before registration was lost");
                    f=new Fixture(); f.awaitWireless(); f.sample(7);
                    f.mContext.listener.onDisplayRemoved(7);
                    f.mContext.listener.onDisplayAdded(8);
                    f.mContext.listener.onDisplayChanged(8);
                    MAIN.callbacks.remove().run();
                    check(f.selected==0,"stale sample delivered");
                    f.sample(8); MAIN.callbacks.remove().run();
                    check(f.selected==8 && Thread.workers.isEmpty(),"event lost or duplicate query");
                    f=new Fixture(); f.awaitWireless(); f.sample(9); f.active=false;
                    MAIN.callbacks.remove().run();
                    check(f.selected==0 && Thread.workers.isEmpty(),"query outlived cancellation");
                    check(PlatformDrivers.pickers==0,"opened connection UI before observing absence");
                    f=new Fixture(); f.awaitWireless(); f.sample(-1); MAIN.callbacks.remove().run();
                    f.mContext.listener.onDisplayChanged(2); f.sample(-1); MAIN.callbacks.remove().run();
                    check(PlatformDrivers.pickers==1 && Thread.workers.isEmpty(),"reopened picker or polled");
                }
                """);
    }

    @Test public void homeRejectionReturnsItsCauseWithoutWaitingForAHost() throws Exception {
        verify("""
                DesktopOperations.success = false;
                DesktopOperations.message = "HOME role assignment denied";
                try { showReady(new DesktopDisplayTarget()); throw new AssertionError("failure lost"); }
                catch (IOException expected) { check(expected.getMessage().contains("HOME role assignment denied"), "cause lost"); }
                check(mStartAttempted && DesktopOperations.completed, "rollback completion not awaited");
                """);
    }

    @Test public void targetAndHostPublicationCannotOvertakeStartCompletion() throws Exception {
        verify("""
                showReady(new DesktopDisplayTarget());
                check(DesktopOperations.completed, "returned before production completion");
                check(CountDownLatch.waits == 1, "must await the exact start callback");
                """);
    }

    @Test public void absentCompletionAndInterruptedWaitCannotPass() throws Exception {
        verify("""
                DesktopOperations.complete = false;
                try { showReady(new DesktopDisplayTarget()); throw new AssertionError("timeout lost"); }
                catch (IOException expected) { check(expected.getMessage().contains("timed out"), "wrong timeout"); }
                CountDownLatch.interrupt = true;
                try { showReady(new DesktopDisplayTarget()); throw new AssertionError("interruption lost"); }
                catch (IOException expected) { check(Thread.interrupted(), "interrupt flag lost"); }
                """);
    }

    @Test public void closedLeaseCannotStartDesktop() throws Exception {
        verify("""
                mClosed = true;
                try { showReady(new DesktopDisplayTarget()); throw new AssertionError("closed lease used"); }
                catch (IllegalStateException expected) { }
                check(!mStartAttempted && !DesktopOperations.requested, "closed lease submitted start");
                """);
    }

    @Test public void allTargetsProbeBeforeStartingDesktop() throws Exception {
        final String launcher = source("DesktopSelfTestLauncher");
        assertFalse(launcher.contains("DesktopOperations.show"));
        assertFalse(launcher.contains("DesktopHomeRoleLease"));
        final String controller = source("DesktopSelfTestController");
        RuntimeSourceFixture.assertOrder(controller, "DesktopSelfTestFreeformProbe.run(", "DesktopSelfTestWindowSuite.run(");
        final String suite = source("DesktopSelfTestWindowSuite");
        final String preparation = suite.substring(suite.indexOf("\"DESKTOP-001\""),
                suite.indexOf("\"DESKTOP-002\""));
        assertTrue(preparation.contains("workspaceLease.showReady(displayTarget)"));
        assertFalse(preparation.contains("target == DesktopSelfTestTarget.SIMULATED"));
    }

    @Test public void independentLaunchPreservesComponentAndExtrasAcrossShellTransport() throws Exception {
        final String probe = source("DesktopSelfTestFreeformProbe");
        assertTrue(probe.contains("\"app \" + displayId"));
        assertFalse(probe.contains("app-direct"));
        assertTrue(probe.contains("intent.toUri(Intent.URI_INTENT_SCHEME)"));
        assertFalse(probe.contains("intent.toUri(0)"));
        assertTrue(source("TaskDisplayAreaLaunchCommand")
                .contains("Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME)"));
    }

    private static String source(String name) throws Exception {
        return Files.readString(Path.of("src/main/java/io/github/mekhontsev/magicdesk/" + name + ".java"));
    }

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("""
                static boolean mClosed, mStartAttempted;
                static class DesktopDisplayTarget { int workspaceDisplayId = 7; }
                static class DesktopSelfTestRunState {
                    long runId = 1;
                    static int expectedClose = -1;
                    static DesktopSelfTestRunState snapshot() { return new DesktopSelfTestRunState(); }
                    static void expectSessionClose(long run, int display) { expectedClose = display; }
                    static void resumeSessionCloseObservation(long run, int display) { expectedClose = -1; }
                }
                enum DesktopSessionPolicy { ISOLATED_SELF_TEST }
                static class ExternalDisplayController { static final long START_TIMEOUT_MS = 50; }
                static class TaskRepository {
                    record ActionResult(boolean success, String message) { }
                    interface ActionCallback { void onComplete(ActionResult result); }
                }
                static class DesktopOperations {
                    static boolean requested, completed, complete = true, success = true;
                    static String message = "ready";
                    static Runnable pending;
                    static boolean showDesktop(DesktopDisplayTarget target, DesktopSessionPolicy policy,
                            TaskRepository.ActionCallback callback) {
                        check(policy == DesktopSessionPolicy.ISOLATED_SELF_TEST, "user workspace touched");
                        requested = true;
                        pending = () -> {
                            check(DesktopSelfTestRunState.expectedClose == 7, "startup rollback could cancel the run");
                            completed = true; callback.onComplete(new TaskRepository.ActionResult(success, message));
                        };
                        return true;
                    }
                }
                static class CountDownLatch {
                    static int waits;
                    static boolean interrupt;
                    boolean ready;
                    CountDownLatch(int count) { }
                    void countDown() { ready = true; }
                    boolean await(long timeout, TimeUnit unit) throws InterruptedException {
                        waits++;
                        if (interrupt) throw new InterruptedException();
                        if (DesktopOperations.complete) DesktopOperations.pending.run();
                        return ready;
                    }
                }
                public static void verify() throws Exception { new Fixture().exercise(); }
                void exercise() throws Exception {
                """ + scenario + "check(DesktopSelfTestRunState.expectedClose == -1, \"session loss observation not restored\");}\n"
                + RuntimeSourceFixture.methods("WorkspaceIsolationLease", "showReady", "requireOpen"));
    }
}
