package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopSelfTestGuardWindowTest {
    @Test public void delayedShowHideAndFailureBelongToTheirRequest() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Context {}
                static class Looper { static Looper getMainLooper() { return new Looper(); } }
                static class Handler {
                    static final Deque<Runnable> queue = new ArrayDeque<>();
                    Handler(Looper ignored) {}
                    void post(Runnable r) { queue.add(r); }
                }
                static class SystemClock { static long uptimeMillis() { return 1; } }
                static class DesktopSelfTestRunState {
                    static long active = 1;
                    static boolean isActive(long id) { return active == id && id > 0; }
                }
                static class DiagnosticsActivity {
                    static final DiagnosticsActivity activity = new DiagnosticsActivity();
                    static int shows, hides; static boolean deny;
                    boolean isChangingConfigurations() { return false; }
                    void releaseSelfTestGuard() { hides++; DesktopSelfTestGuardWindow.stopped(this, false); }
                    static void showGuard(Context context, long id) {
                        shows++;
                        if (deny) throw new IllegalStateException("launch denied");
                        DesktopSelfTestGuardWindow.resumed(activity, id);
                    }
                }
                static class DesktopSelfTestPhoneInputGuard {
                    static void noteWindowShown() {}
                    static void noteWindowHidden() {}
                }
                static class DesktopSelfTestSteps {
                    static String usefulMessage(Throwable t) { return t.getMessage(); }
                }
                static class EventDrivenWaits {
                    enum Reason { SELF_TEST_GUARD_WINDOW }
                    static void await(Object lock, Reason reason, long remaining) throws InterruptedException {
                        Handler.queue.remove().run();
                    }
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("DesktopSelfTestGuardWindow",
                        "DesktopSelfTestGuardWindow").replace("WeakReference", "java.lang.ref.WeakReference") + """
                public static void verify() throws Exception {
                    Context context = new Context();
                    // Timed-out show stays in the UI queue; a second request for the SAME run supersedes it.
                    try {
                        DesktopSelfTestGuardWindow.showAndWait(context, 1, 0);
                        throw new AssertionError("missing resume was acknowledged");
                    } catch (IOException expected) { check(expected.getMessage().contains("timed out"), "cause"); }
                    DesktopSelfTestGuardWindow.showAndWait(context, 1, 500);
                    check(DiagnosticsActivity.shows == 1, "stale show launched another Activity");
                    DesktopSelfTestGuardWindow.stopped(DiagnosticsActivity.activity, false);
                    check(DesktopSelfTestGuardWindow.hideAndWait(500), "stopped Activity should already be hidden");
                    DesktopSelfTestGuardWindow.showAndWait(context, 1, 500);
                    check(DiagnosticsActivity.hides == 0, "stale hide released the current guard");
                    // Old Activity is still visible: a new run needs its own onResume.
                    DesktopSelfTestRunState.active = 2;
                    DiagnosticsActivity.deny = true;
                    try {
                        DesktopSelfTestGuardWindow.showAndWait(context, 2, 500);
                        throw new AssertionError("prior run's resume accepted");
                    } catch (IOException expected) { check(expected.getMessage().contains("launch denied"), "wrong cause"); }
                    check(DesktopSelfTestGuardWindow.hideAndWait(500), "cleanup failed after launch error");
                    check(!DesktopSelfTestGuardWindow.isVisible() && DiagnosticsActivity.hides == 1, "guard leaked");
                }
                """);
    }
}
