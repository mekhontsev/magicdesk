package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import static org.junit.Assert.*;

public final class AppUpdatePowerTest {
    private static final String BUNDLE = """
            static class Bundle {
                Map<String,Object> values = new HashMap<>();
                void putString(String k, String v) { values.put(k, v); }
                void putLong(String k, long v) { values.put(k, v); }
                void putBoolean(String k, boolean v) { values.put(k, v); }
                String getString(String k, String fallback) { return (String) values.getOrDefault(k, fallback); }
                long getLong(String k) { return (Long) values.getOrDefault(k, 0L); }
                boolean getBoolean(String k) { return (Boolean) values.getOrDefault(k, false); }
            }
            """;

    @Test public void snapshotIsBoundedAndDoesNotExtendTheLease() throws Exception {
        RuntimeSourceFixture.verify(BUNDLE
                + RuntimeSourceFixture.nestedClass("AppUpdatePowerState", "AppUpdatePowerState") + """
                static void rejects(Runnable r) {
                    try { r.run(); throw new AssertionError("accepted invalid state"); }
                    catch (IllegalArgumentException expected) { }
                }
                public static void verify() {
                    var saved = new AppUpdatePowerState("owner", 3000, false);
                    check(saved.remaining(1000) == 2000, "remaining time");
                    check(saved.bridgeDuration(1000, 1000) == 1000, "worker bound");
                    check(saved.bridgeDuration(2500, 1000) == 500, "lease bound");
                    check(saved.bridgeDuration(3000, 1000) == 0, "expired bridge");
                    check(AppUpdatePowerState.fromBundle(saved.toBundle(), 1500).equals(saved), "round trip");
                    check(new AppUpdatePowerState("", 0, true).bridgeDuration(1000, 5000) == 5000, "black-only bridge");
                    check(!new AppUpdatePowerState("", 0, false).requested(), "off state requested restoration");
                    rejects(() -> new AppUpdatePowerState(null, 0, false));
                    rejects(() -> new AppUpdatePowerState("owner", 0, false));
                    rejects(() -> new AppUpdatePowerState("", 1000, false));
                    rejects(() -> AppUpdatePowerState.fromBundle(null, 0));
                    rejects(() -> AppUpdatePowerState.fromBundle(new AppUpdatePowerState("owner", 1_800_001, false).toBundle(), 0));
                }
                """);
    }

    @Test public void resumeIsOneShotAndBelongsToTheUpdatingApp() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", BUNDLE
                + "static class AppUpdateReceipt { static final int MAX_BYTES = " + AppUpdateReceipt.MAX_BYTES + ";"
                + RuntimeSourceFixture.methods("AppUpdateReceipt", "diagnostic") + "}"
                + RuntimeSourceFixture.nestedClass("AppUpdatePowerState", "AppUpdatePowerState") + """
                static class Binder { static int caller = 10001; static int getCallingUid() { return caller; } }
                static class SystemClock { static long now = 100; static long uptimeMillis() { return now; } }
                Object mLock = new Object();
                int mAppUid = 10001;
                String mUpdateId = "update", mResumeError;
                long mResumeDeadline;
                boolean mClosed, mClaimed, mResumed;
                AppUpdatePowerState mPower = new AppUpdatePowerState("lease", 5000, true);
                static void rejects(Runnable r) {
                    try { r.run(); throw new AssertionError("accepted stale/foreign resume"); }
                    catch (IllegalStateException | SecurityException expected) { }
                }
                public static void verify() {
                    Fixture f = new Fixture();
                    rejects(() -> f.claimPowerState("update"));
                    f.mResumeDeadline = 1000;
                    rejects(() -> f.completeResume("update", ""));
                    rejects(() -> f.claimPowerState("another"));
                    Binder.caller = 10002;
                    rejects(() -> f.claimPowerState("update"));
                    Binder.caller = 10001;
                    var state = f.claimPowerState("update");
                    check(state.getLong("resumeDeadline") == 1000 && state.getBoolean("blackScreen"), "lost resume context");
                    rejects(() -> f.claimPowerState("update"));
                    f.completeResume("update", "");
                    check(f.mResumed && f.mResumeError.isEmpty(), "no acknowledgement");
                    rejects(() -> f.completeResume("update", ""));
                    f.mResumed = false;
                    SystemClock.now = 1000;
                    rejects(() -> f.completeResume("update", ""));
                    SystemClock.now = 100;
                    f.mClosed = true;
                    rejects(() -> f.completeResume("update", ""));
                    f.mClosed = false;
                    f.completeResume("update", "x".repeat(2000));
                    check(f.mResumeError.equals(AppUpdateReceipt.diagnostic("x".repeat(2000))), "unbounded receipt detail");
                }
                """ + RuntimeSourceFixture.methods("ShellAppUpdateService", "claimPowerState", "completeResume", "requireResume"),
                "BoundedText");
    }

    @Test public void onlySuccessfulClaimAcknowledgesAndOnlyFromResumeWorker() throws Exception {
        String restore = RuntimeSourceFixture.methods("AppUpdateResumeActivity", "restorePower")
                .replace("android.content.Context", "Object").replace("android.os.SystemClock", "Clock");
        RuntimeSourceFixture.verify(BUNDLE
                + RuntimeSourceFixture.nestedClass("AppUpdatePowerState", "AppUpdatePowerState") + restore + """
                static class Log { static void w(String tag, String msg, Throwable cause) {} }
                static class ShellAccess { static String usefulMessage(Throwable error) { return error.toString(); } }
                static class Clock { static long uptimeMillis() { return 1; } static long elapsedRealtime() { return 1; } }
                static class IAppUpdateWorker {
                    boolean claimed;
                    volatile int receipts;
                    volatile Thread receiptThread;
                    volatile String result;
                    Bundle claimPowerState(String id) {
                        if (claimed) throw new IllegalStateException("already claimed");
                        claimed = true;
                        var b = new AppUpdatePowerState("", 0, true).toBundle();
                        b.putLong("resumeDeadline", 10000);
                        return b;
                    }
                    void completeResume(String id, String msg) {
                        result = msg; receiptThread = Thread.currentThread(); ++receipts;
                    }
                }
                static class AutomationMainThread {
                    static final BlockingQueue<Runnable> messages = new LinkedBlockingQueue<>();
                    static <T> CompletableFuture<T> submit(Callable<T> call) {
                        var f = new CompletableFuture<T>();
                        messages.add(() -> { try { f.complete(call.call()); } catch (Exception e) { f.completeExceptionally(e); } });
                        return f;
                    }
                }
                static class AutomationCommandRuntime {
                    static AutomationCommandRuntime get(Object ignored) { return new AutomationCommandRuntime(); }
                    final AutomationCommandRuntime commands = this;
                    void restoreUpdatePower(AppUpdatePowerState power) {}
                }
                static class ControlActivity {
                    static CompletableFuture<Boolean> frame;
                    static void requestBlackScreen(boolean enabled, boolean back, CompletableFuture<Boolean> result) { frame = result; }
                }
                public static void verify() throws Exception {
                    for (boolean success : new boolean[]{true, false}) {
                        var worker = new IAppUpdateWorker();
                        var owner = new Thread(() -> restorePower(null, worker, "update"));
                        owner.start();
                        var apply = AutomationMainThread.messages.poll(2, TimeUnit.SECONDS);
                        check(apply != null, "first owner never requested restoration");
                        restorePower(null, worker, "update");
                        check(worker.receipts == 0, "rejected duplicate completed the original restoration");
                        apply.run();
                        if (success) ControlActivity.frame.complete(true);
                        else ControlActivity.frame.completeExceptionally(new IllegalStateException("frame refused"));
                        owner.join(2000);
                        check(!owner.isAlive() && worker.receipts == 1, "missing/duplicate receipt");
                        check(worker.receiptThread == owner, "synchronous Binder acknowledgement ran on UI callback");
                        check(success ? worker.result.isEmpty() : worker.result.contains("frame refused"), "wrong receipt outcome");
                    }
                }
                """);
    }

    @Test public void workerBridgesReplacementAndAlwaysReleases() throws Exception {
        String run = RuntimeSourceFixture.methods("ShellAppUpdateService", "run");
        int powerBridge = run.indexOf("acquirePowerBridge()");
        int openSession = run.indexOf(".openSession(mSessionId)");
        int attempting = run.indexOf("commitAttempted = true");
        assertTrue(powerBridge >= 0 && openSession > powerBridge && attempting > openSession
                && run.indexOf("session.commit(callback)") > attempting);
        assertTrue(run.contains("EventDrivenWaits.Reason.APP_UPDATE_RESUME"));
        String cleanup = RuntimeSourceFixture.finallyBlock("ShellAppUpdateService", "run");
        assertTrue(cleanup.contains("mPowerBridge.release()"));
        RuntimeSourceFixture.assertOrder(cleanup, "mPowerBridge.release()", "System.exit(0)");
        String power = RuntimeSourceFixture.methods("ShellAppUpdateService", "acquirePowerBridge");
        assertFalse(power.contains("ACQUIRE_CAUSES_WAKEUP"));
        assertTrue(power.contains("mPowerBridge.acquire(duration)"));
        String restore = RuntimeSourceFixture.methods("AppUpdateResumeActivity", "restorePower");
        assertTrue(restore.contains("restored.isDone()"));
        RuntimeSourceFixture.assertOrder(restore, "restoreUpdatePower(power)", "restored.complete(true)");
        assertFalse(restore.contains("SharedPreferences"));
    }
}
