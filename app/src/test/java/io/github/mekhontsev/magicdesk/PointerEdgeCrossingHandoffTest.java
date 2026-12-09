package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/** Runs the production edge hover with host stubs: only a released frame drag crosses with the pointer. */
public final class PointerEdgeCrossingHandoffTest {
    @Test public void plainHoverPastAnEdgeAlignedWindowMovesOnlyThePointer() throws Exception {
        verify("""
                var c = new Crossing();
                c.onHover(0, DisplayArrangement.Edge.RIGHT, hover(3391, 930), 930f, true);
                check(c.crossings == 1, "the pointer did not cross");
                c.routed.run();
                check(c.landings == 1, "the landing did not start");
                check(WindowPointerHandoff.carried.isEmpty(), "a window moved without a drag");
                """);
    }

    @Test public void aReleasedDragFollowsOnlyAfterTheRouteMoved() throws Exception {
        verify("""
                var c = new Crossing();
                WindowEdgeDrag.pending = new WindowEdgeDrag.Released(0, 7, DisplayArrangement.Edge.RIGHT);
                c.onHover(0, DisplayArrangement.Edge.RIGHT, hover(3391, 930), 930f, true);
                check(WindowPointerHandoff.carried.isEmpty(), "the window moved before the pointer crossed");
                c.routed.run();
                check(WindowPointerHandoff.carried.equals(List.of(7)), "the released window did not follow");
                """);
    }

    @Test public void aFailedRetargetDuringADragLeavesTheWindow() throws Exception {
        verify("""
                var c = new Crossing();
                c.accept = false;
                WindowEdgeDrag.pending = new WindowEdgeDrag.Released(0, 7, DisplayArrangement.Edge.RIGHT);
                c.onHover(0, DisplayArrangement.Edge.RIGHT, hover(3391, 930), 930f, true);
                check(c.cancelled == 1, "the refused crossing was not abandoned");
                check(WindowPointerHandoff.carried.isEmpty(), "a refused crossing moved the window");
                check(WindowEdgeDrag.pending == null, "the refused crossing kept the drag for a later one");
                """);
    }

    @Test public void aRouteThatMovesAfterTheCrossingWasAbandonedCarriesNothing() throws Exception {
        verify("""
                var c = new Crossing();
                WindowEdgeDrag.pending = new WindowEdgeDrag.Released(0, 7, DisplayArrangement.Edge.RIGHT);
                c.onHover(0, DisplayArrangement.Edge.RIGHT, hover(3391, 930), 930f, true);
                c.mLanding = null; // the route-move timeout abandoned this crossing
                c.routed.run();
                check(WindowPointerHandoff.carried.isEmpty(), "an abandoned crossing moved the window");
                """);
    }

    @Test public void aHoverThatDoesNotCrossDropsTheReleasedDrag() throws Exception {
        verify("""
                var c = new Crossing();
                WindowEdgeDrag.pending = new WindowEdgeDrag.Released(0, 7, DisplayArrangement.Edge.RIGHT);
                c.onHover(0, DisplayArrangement.Edge.RIGHT, hover(3390, 930), 930f, false);
                check(c.crossings == 0 && WindowEdgeDrag.pending == null, "a hover off the edge kept the drag");
                c.onHover(0, DisplayArrangement.Edge.RIGHT, hover(3391, 930), 930f, true);
                c.routed.run();
                check(WindowPointerHandoff.carried.isEmpty(), "a later crossing carried an earlier drag");
                """);
    }

    private static void verify(final String body) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class Log {
                    static final int DEBUG = 3;
                    static boolean isLoggable(String tag, int level) { return false; }
                    static void d(String tag, String message) { }
                    static void i(String tag, String message) { }
                }
                static class MotionEvent {
                    static final int ACTION_HOVER_ENTER = 9, ACTION_HOVER_MOVE = 7;
                    final float x, y;
                    MotionEvent(float x, float y) { this.x = x; this.y = y; }
                    int getActionMasked() { return ACTION_HOVER_MOVE; }
                    int getDeviceId() { return 1; }
                    float getRawX() { return x; }
                    float getRawY() { return y; }
                }
                static MotionEvent hover(float x, float y) { return new MotionEvent(x, y); }
                static class Handler {
                    void removeCallbacks(Runnable r) { }
                    void postDelayed(Runnable r, long delay) { }
                }
                static class RuntimeDelays {
                    enum Reason { INPUT_GESTURE }
                    static void schedule(Handler handler, Runnable r, Reason reason, long delay) { }
                }
                static class DisplayArrangementSet {
                    record Member(String key, int displayId, int width, int height) { }
                    final List<Member> members = List.of(new Member("phone", 0, 3392, 2400),
                            new Member("monitor", 2, 1920, 1080));
                    Member byDisplay(int id) { for (Member m : members) if (m.displayId() == id) return m; return null; }
                    Member byKey(String key) { for (Member m : members) if (m.key().equals(key)) return m; return null; }
                }
                static class WindowEdgeDrag {
                    record Released(int displayId, int taskId, DisplayArrangement.Edge edge) { }
                    static Released pending;
                    static Released claim(int displayId, DisplayArrangement.Edge edge) {
                        Released drag = pending;
                        pending = null;
                        return drag != null && drag.displayId() == displayId && drag.edge() == edge ? drag : null;
                    }
                }
                static class WindowPointerHandoff {
                    static final List<Integer> carried = new ArrayList<>();
                    static void carry(DisplayArrangementSet set, DisplayArrangement arrangement,
                            DisplayArrangementSet.Member source, WindowEdgeDrag.Released drag, int along) {
                        carried.add(drag.taskId());
                    }
                }
                interface Input { int readyDisplay(); boolean crossTo(int displayId, Runnable ready); }
                static class Crossing {
                    static final String TAG = "test";
                    static final long CORRECTION_PACING_MS = 40, ROUTE_MOVE_TIMEOUT_MS = 2000;
                    final Handler mHandler = new Handler();
                    PointerLanding mLanding;
                    int mLandingDisplay = -1;
                    boolean mAwaitingReport;
                    Runnable mPendingCorrection = () -> { };
                    final Runnable mLandingTimeout = () -> { };
                    final Runnable mRouteMoveTimeout = () -> { };
                    final DisplayArrangementSet mSet = new DisplayArrangementSet();
                    final DisplayArrangement mArrangement = DisplayArrangement.of(List.of(
                            new DisplayArrangement.Screen("phone", 0, 0, 3392, 2400),
                            new DisplayArrangement.Screen("monitor", 3392, 600, 1920, 1080)));
                    boolean accept = true;
                    int crossings, landings, cancelled;
                    Runnable routed;
                    final Input mInput = new Input() {
                        public int readyDisplay() { return 0; }
                        public boolean crossTo(int displayId, Runnable ready) {
                            crossings++;
                            routed = ready;
                            return accept;
                        }
                    };
                    void setCatcher(int displayId, DisplayArrangement.Edge edge) { }
                    void applyLanding(PointerLanding.Move move) { landings++; }
                    void cancelLanding() { cancelled++; mLanding = null; }
                """ + RuntimeSourceFixture.methods("PointerEdgeCrossing", "onHover")
                + "}\npublic static void verify() throws Exception {" + body + "}\n",
                "DisplayArrangement", "PointerLanding");
    }
}
