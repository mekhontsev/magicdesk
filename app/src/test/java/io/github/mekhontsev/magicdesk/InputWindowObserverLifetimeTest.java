package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class InputWindowObserverLifetimeTest {
    @Test public void closingOneSourceRetiresOnlyItsSnapshotAndWaiters() throws Exception {
        verify("""
                var a = new Source(); var b = new Source(); a.start(); b.start();
                check(a.latestSnapshot().available && b.latestSnapshot().available, "missing initial sample");
                a.close(); a.close();
                check(!a.latestSnapshot().available, "closed source retained published topology");
                check(!a.isAvailable() && b.isAvailable(), "mixed lifetimes");
                check(Source.diagnostics().contains("activeSources=1"), Source.diagnostics());
                check(!a.awaitChangeAfter(0, 100, () -> false), "closed source authorized commit");
                b.close();
                check(Source.diagnostics().contains("activeSources=0"), Source.diagnostics());
                """);
    }

    @Test public void closingBetweenACommitAndAWaitersReturnDoesNotConfirmFocus() throws Exception {
        verify("""
                var a = new Source(); a.start(); long before = a.checkpoint();
                // The condition and publication use the same monitor as a woken waiter.
                EventDrivenWaits.wakeup = () -> { a.publishCurrent(new InputWindowHandle[0]); a.close(); };
                check(!a.awaitChangeAfter(before, 1000, () -> false), "retired commit reported success");
                """);
    }

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class InputWindowHandle {}
                record Pair<A,B>(A first,B second) {}
                static class WindowInfosListener {
                    static class DisplayInfo {}
                    Pair<InputWindowHandle[],DisplayInfo[]> register() { return new Pair<>(new InputWindowHandle[0], null); }
                    void unregister() {}
                }
                static class FrameworkInputWindowState {
                    record Snapshot(boolean available) { static Snapshot unavailable() { return new Snapshot(false); } }
                }
                static class Log { static void w(String tag, String message, Throwable t) {} }
                static class EventDrivenWaits {
                    enum Reason { INPUT_WINDOW_COMMIT }
                    static Runnable wakeup;
                    static void await(Object lock, Reason reason, long millis) { wakeup.run(); }
                }
                static class Source implements Closeable {
                    static final String TAG = "";
                    static String sLastState = "not-started", sLastError = "none";
                    static final java.util.concurrent.atomic.AtomicInteger ACTIVE_SOURCES = new java.util.concurrent.atomic.AtomicInteger();
                    static final java.util.concurrent.atomic.AtomicLong EVENTS = new java.util.concurrent.atomic.AtomicLong(),
                            WAITS = new java.util.concurrent.atomic.AtomicLong(), TIMEOUTS = new java.util.concurrent.atomic.AtomicLong();
                    final Object mLock = new Object();
                    final LatestOperationSerializer mPublications = new LatestOperationSerializer();
                    boolean mClosed, mStarting, mRegistered;
                    long mGeneration;
                    FrameworkInputWindowState.Snapshot mLatestSnapshot = FrameworkInputWindowState.Snapshot.unavailable();
                    final WindowInfosListener mWindowInfosListener = new WindowInfosListener();
                    interface Listener { void onInputWindowsChanged(FrameworkInputWindowState.Snapshot s); }
                    Listener mObservationListener;
                    static FrameworkInputWindowState.Snapshot snapshotFromHandles(InputWindowHandle[] h) {
                        return new FrameworkInputWindowState.Snapshot(h != null);
                    }
                """ + RuntimeSourceFixture.topLevelMethods("FrameworkInputWindowObservationSource", "start",
                        "close", "checkpoint", "diagnostics", "awaitChangeAfter", "isAvailable", "publish",
                        "publishCurrent", "latestSnapshot", "usefulMessage").replace("final BooleanSupplier",
                                "final java.util.function.BooleanSupplier")
                + "} public static void verify() throws Exception {" + scenario + "}", "LatestOperationSerializer");
    }
}
