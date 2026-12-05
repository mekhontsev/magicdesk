package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class AppLogViewerLifecycleTest {
    @Test public void aReadyCallbackCannotUndoManualPause() throws Exception {
        RuntimeSourceFixture.verify("""
                Object mStream = new Object();
                boolean mStarting, mDestroyed, mPaused;
                int starts;
                final Status mStatus = new Status();
                static class Status { void setText(Object value) {} }
                static class R { static class string {
                    static int app_logs_unavailable, app_logs_stopped; } }
                static class ShellAccess {
                    static Snapshot current = new Snapshot();
                    static Snapshot currentSnapshot() { return current; }
                    static class Snapshot {
                    boolean ready; String error = "";
                    boolean isReady() { return ready; }
                } }
                void runOnUiThread(Runnable callback) { callback.run(); }
                String getString(int res, Object value) { return ""; }
                void closeStream() { mStarting = false; mStream = null; }
                void startStream() { starts++; mStarting = true; }
                public static void verify() {
                    Fixture f = new Fixture();
                    f.toggleStream();
                    var snapshot = ShellAccess.current;
                    f.onShellStateChanged(snapshot);
                    snapshot.ready = true;
                    f.onShellStateChanged(snapshot);
                    f.onShellStateChanged(snapshot);
                    check(f.starts == 0, "ready callback resumed paused reader");
                    f.toggleStream();
                    check(f.starts == 1, "manual resume did not open stream");
                    snapshot.ready = false;
                    f.onShellStateChanged(snapshot);
                    snapshot.ready = true;
                    f.onShellStateChanged(snapshot);
                    check(f.starts == 2, "service reconnection did not restore active reader");
                }
                """ + RuntimeSourceFixture.methods("AppLogViewerActivity", "toggleStream", "onShellStateChanged"));
    }
}
