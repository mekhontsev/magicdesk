package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DisplayViewerConnectionTest {
    @Test public void motionOwnsOneTransformedCopyBeforeCrossingTheQueue() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Matrix { int scale = 3; }
                static class MotionEvent {
                    int x;
                    boolean recycled;
                    static int copies, recycles;
                    static MotionEvent obtain(MotionEvent source) {
                        copies++; MotionEvent event = new MotionEvent(); event.x = source.x; return event;
                    }
                    void transform(Matrix matrix) { x *= matrix.scale; }
                    void recycle() { check(!recycled, "double recycle"); recycled = true; recycles++; }
                }
                final Deque<Runnable> jobs = new ArrayDeque<>();
                final Executor mWorker = jobs::add;
                final List<Integer> seen = new ArrayList<>();
                interface Lease { boolean motion(MotionEvent event); }
                Lease mLease = event -> { check(!event.recycled, "queued event recycled"); seen.add(event.x); return true; };
                long mGeneration;
                final List<Long> delivered = new ArrayList<>();
                void delivered(long gen, boolean accepted) { check(accepted, "lost viewer verdict"); delivered.add(gen); }
                void failed(long gen, Exception e) { throw new AssertionError(e); }
                public static void verify() {
                    var f = new Fixture(); var m = new Matrix(); var e = new MotionEvent(); e.x = 7;
                    f.motion(e, m);
                    check(e.x == 7 && !e.recycled, "framework event was consumed or modified");
                    m.scale = 5; e.x = 9; f.jobs.remove().run();
                    check(f.seen.equals(List.of(21)) && f.delivered.equals(List.of(0L)),
                            "queued coordinates changed with the UI");
                    f.motion(e, m); f.mGeneration++; f.jobs.remove().run();
                    check(f.seen.size() == 1 && f.delivered.size() == 1 && MotionEvent.copies == 2 && MotionEvent.recycles == 2,
                            "stale or duplicate motion delivery/ownership");
                }
                """ + RuntimeSourceFixture.methods("DisplayViewerConnection", "motion"));
    }

    @Test public void deadLeaseInvalidatesOnceAndStaleFailuresCannotInvalidateNewBinding() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Main {
                    Deque<Runnable> queue = new ArrayDeque<>();
                    void post(Runnable r) { queue.add(r); }
                    void drain() { while (!queue.isEmpty()) queue.remove().run(); }
                }
                static final Main MAIN = new Main();
                interface IDisplayViewer {
                    IDisplayViewer asBinder();
                    void unlinkToDeath(Object recipient, int flags);
                    void close() throws Exception;
                }
                static class Lease implements IDisplayViewer {
                    int unlinked, closed;
                    public IDisplayViewer asBinder() { return this; }
                    public void unlinkToDeath(Object recipient, int flags) { unlinked++; }
                    public void close() { closed++; }
                }
                IDisplayViewer mLease;
                Object mDeathRecipient;
                long mGeneration = 1;
                final List<Throwable> failures = new ArrayList<>();
                final java.util.function.Consumer<Throwable> mFailure = failures::add;
                static void report(Exception error) {}
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    Lease first = new Lease(); f.mLease = first; f.mDeathRecipient = new Object();
                    f.failed(1, new IOException("binder died"));
                    f.failed(1, new IOException("input failed")); MAIN.drain();
                    check(f.failures.size() == 1 && f.mGeneration == 2 && f.mLease == null,
                            "dead binding was not invalidated exactly once");
                    check(first.unlinked == 1 && first.closed == 1, "lease was not released exactly once");
                    Lease second = new Lease(); f.mLease = second; f.mGeneration = 3;
                    f.failed(1, new IOException("old binder death")); MAIN.drain();
                    check(f.failures.size() == 1 && f.mLease == second, "old death invalidated new binding");
                    f.failed(3, new IOException("failure in flight"));
                    f.mGeneration = 4; f.mLease = new Lease(); MAIN.drain();
                    check(f.failures.size() == 1 && f.mLease != null, "stale UI callback invalidated replacement");
                }
                """ + RuntimeSourceFixture.methods("DisplayViewerConnection", "failed", "release")
                        .replace("throws android.os.RemoteException", "throws Exception"));
    }

    @Test public void refusedInputKeepsTheBindingAndIsReportedOncePerBinding() throws Exception {
        RuntimeSourceFixture.verify("""
                static class CompatibilityDiagnostics {
                    static int records;
                    static void record(String code, String message, String detail) { records++; }
                }
                volatile long mGeneration = 1;
                long mRefusalReported;
                Object mLease = new Object();
                public static void verify() {
                    Fixture f = new Fixture();
                    Object lease = f.mLease;
                    f.delivered(1, true);
                    check(CompatibilityDiagnostics.records == 0, "accepted input was reported");
                    f.delivered(1, false);
                    f.delivered(1, false);
                    check(CompatibilityDiagnostics.records == 1, "refusals were not reported once per binding");
                    check(f.mLease == lease && f.mGeneration == 1, "refused input ended the binding");
                    f.delivered(0, false);
                    check(CompatibilityDiagnostics.records == 1, "a replaced binding reported a refusal");
                    f.mGeneration = 2;
                    f.delivered(2, false);
                    check(CompatibilityDiagnostics.records == 2, "a new binding's refusal was not reported");
                }
                """ + RuntimeSourceFixture.methods("DisplayViewerConnection", "delivered"));
    }
}
