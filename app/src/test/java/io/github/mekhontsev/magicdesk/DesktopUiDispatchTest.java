package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopUiDispatchTest {
    @Test public void dispatchTimeoutRevokesOnlyWorkThatHasNotStarted() throws Exception {
        RuntimeSourceFixture.verify("static " + RuntimeSourceFixture.nestedClass(
                "DesktopActivityLaunchResult", "DesktopActivityLaunchResult")
                + RuntimeSourceFixture.methods("DesktopUiGateway", "dispatchLaunch", "observeLaunch", "callUi") + """
                static class SystemClock { static long now; static long uptimeMillis() { return now; } }
                static class EventDrivenWaits {
                    enum Reason { ACTIVITY_LAUNCH_RESULT }
                    static void await(Object monitor, Reason reason, long millis) throws InterruptedException {
                        SystemClock.now += millis;
                    }
                }
                static class Looper {
                    static Object main = new Object(), thread;
                    static Object getMainLooper() { return main; }
                    static Object myLooper() { return thread; }
                }
                static class ShellAccess { static String usefulMessage(Throwable t) { return t.getMessage(); } }
                static class DesktopShellActivity { int getCurrentDisplayId() { return 4; } }
                final DesktopShellActivity host = new DesktopShellActivity();
                boolean isCurrentHost(DesktopShellActivity candidate) { return candidate == host; }
                static class Handler {
                    boolean accept = true, immediate;
                    Runnable queued;
                    boolean post(Runnable action) {
                        if (!accept) return false;
                        if (immediate) action.run(); else queued = action;
                        return true;
                    }
                }
                final Handler mMainHandler = new Handler();
                static final String TAG = "test";
                static class Log { static void w(String tag, String m, Throwable t) { } }
                public static void verify() {
                    Fixture f = new Fixture();
                    int[] calls = {0};
                    var before = observeLaunch(10, c -> f.dispatchLaunch(f.host, 4, c, () -> calls[0]++));
                    check(before.isDefinitiveFailure(), "queued timeout must be definitive");
                    f.mMainHandler.queued.run();
                    check(calls[0] == 0, "expired launch was still sent");
                    f.mMainHandler.immediate = true;
                    var after = observeLaunch(10, c -> f.dispatchLaunch(f.host, 4, c, () -> calls[0]++));
                    check(!after.succeeded() && !after.isDefinitiveFailure() && calls[0] == 1,
                            "in-flight timeout incorrectly reported rejection or success");
                    var stale = observeLaunch(10, c -> f.dispatchLaunch(new DesktopShellActivity(), 4, c,
                            () -> calls[0]++));
                    check(stale.isDefinitiveFailure() && calls[0] == 1, "stale host acted");
                    var failed = observeLaunch(10, c -> f.dispatchLaunch(f.host, 4, c,
                            () -> { throw new IllegalStateException("launch failed"); }));
                    check(failed.isDefinitiveFailure() && failed.error.equals("launch failed"), "dispatch error lost");
                    var success = observeLaunch(10, c -> f.dispatchLaunch(f.host, 4, c,
                            () -> c.onComplete(DesktopActivityLaunchResult.observedTask(10, 4, false))));
                    check(success.taskId == 10 && success.hasObservedTask(), "lost task observation");
                    f.mMainHandler.accept = false;
                    check(observeLaunch(10, c -> f.dispatchLaunch(f.host, 4, c, () -> calls[0]++))
                            .isDefinitiveFailure(), "refused post reported dispatch");
                    Looper.thread = Looper.main;
                    check(observeLaunch(10, c -> { throw new AssertionError(); }).isDefinitiveFailure(),
                            "UI thread would block itself");
                    check(f.callUi(() -> 3, -1) == 3, "UI call was not inline");
                    Looper.thread = null;
                    f.mMainHandler.accept = true; f.mMainHandler.immediate = false;
                    Thread.currentThread().interrupt();
                    try {
                        check(f.callUi(() -> ++calls[0], -1) == -1 && Thread.currentThread().isInterrupted(),
                                "lost cancellation or interrupted state");
                    } finally { Thread.interrupted(); }
                    f.mMainHandler.queued.run();
                    check(calls[0] == 1, "cancelled UI action was executed later");
                }
                """);
    }
}
