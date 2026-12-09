package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopTaskbarTouchDispatchTest {
    @Test
    public void buttonClickPrecedesRevealDismissalAndEdgeGesturesStayConsumed() throws Exception {
        RuntimeSourceFixture.verify("""
                static final ArrayDeque<Runnable> queue = new ArrayDeque<>();
                static final ArrayList<String> events = new ArrayList<>();
                static boolean attached = true, immediateClick;
                static final class MotionEvent {
                    static final int ACTION_DOWN = 0, ACTION_UP = 1, ACTION_MOVE = 2,
                            ACTION_CANCEL = 3, ACTION_OUTSIDE = 4;
                    final int action;
                    MotionEvent(int action) { this.action = action; }
                    int getActionMasked() { return action; }
                }
                static class FrameLayout {
                    boolean handled = true;
                    public boolean dispatchTouchEvent(MotionEvent event) {
                        events.add("control:" + event.action);
                        if (event.action == MotionEvent.ACTION_UP) {
                            Runnable click = () -> { if (attached) events.add("click"); };
                            if (immediateClick) click.run(); else queue.add(click);
                        }
                        return handled;
                    }
                }
                static final class Dock {
                    boolean handled;
                    boolean touch(MotionEvent event) {
                        events.add("dock:" + event.action);
                        if (!handled) return false;
                        if (event.action == MotionEvent.ACTION_UP) {
                            Runnable click = () -> { if (attached) events.add("click"); };
                            if (immediateClick) click.run(); else queue.add(click);
                        }
                        return true;
                    }
                }
                static final class DesktopTaskbarHost {
                    static void dispatchEdgeInput(int displayId, MotionEvent event) {
                        events.add("edge:" + event.action);
                        if (event.action == MotionEvent.ACTION_UP) {
                            queue.add(() -> { attached = false; events.add("dismiss"); });
                        }
                    }
                }
                record Definition(boolean statusBand) { }
                static boolean mBandsHidden, mConcealPanels;
                static class Panel extends FrameLayout {
                    boolean hiddenTouch, mEdgeHidden;
                    int mDisplayId;
                    Definition definition = new Definition(false);
                    final Dock dock = new Dock();
                    void dispatchEdgeInput(MotionEvent event) { DesktopTaskbarHost.dispatchEdgeInput(mDisplayId,event); }
                    /** Concealment as the panel applies it without a pointer reveal. */
                    void conceal(boolean hidden) { mConcealPanels = hidden; mEdgeHidden = concealed(); }
                """ + RuntimeSourceFixture.methods("DesktopChromeActivity", "concealed", "dispatchTouchEvent") + """
                }
                static void drain() { while (!queue.isEmpty()) queue.remove().run(); }
                static void reset() { drain(); events.clear(); attached = true; }
                public static void verify() {
                    for (boolean immediate : new boolean[] {false, true}) for (boolean magnified : new boolean[] {false, true}) {
                        reset(); immediateClick = immediate;
                        Panel panel = new Panel();
                        panel.dock.handled = magnified;
                        check(panel.dispatchTouchEvent(new MotionEvent(MotionEvent.ACTION_DOWN)), "down lost");
                        check(panel.dispatchTouchEvent(new MotionEvent(MotionEvent.ACTION_UP)), "up lost");
                        drain();
                        check(events.contains("click"), "detachment cancelled button click: " + events);
                        check(events.indexOf("click") < events.indexOf("dismiss"), "dismiss preceded click");
                        check(events.stream().filter(e -> e.equals("click")).count() == 1, "dock duplicated button click");
                        check(!magnified || events.stream().noneMatch(e -> e.startsWith("control:")),
                                "consumed dock event leaked to the underlying View");
                    }
                    for (int end : new int[] {MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL}) {
                        reset();
                        Panel panel = new Panel(); panel.mEdgeHidden = true;
                        check(panel.dispatchTouchEvent(new MotionEvent(MotionEvent.ACTION_DOWN)), "edge down escaped");
                        panel.mEdgeHidden = false;
                        check(panel.dispatchTouchEvent(new MotionEvent(MotionEvent.ACTION_MOVE)), "edge move escaped");
                        check(panel.dispatchTouchEvent(new MotionEvent(end)), "edge end escaped");
                        drain();
                        check(events.stream().noneMatch(e -> e.startsWith("control:")),
                                "reveal gesture clicked exposed controls: " + events);
                        check(events.stream().noneMatch(e -> e.startsWith("dock:")), "reveal gesture reached the dock");
                        check(!panel.hiddenTouch, "edge tracking survived termination");
                        reset();
                        panel.dispatchTouchEvent(new MotionEvent(MotionEvent.ACTION_DOWN));
                        panel.dispatchTouchEvent(new MotionEvent(MotionEvent.ACTION_UP));
                        drain();
                        check(events.contains("click"), "next ordinary tap was consumed");
                    }
                    // Auto-hide does not conceal a status band, so its taps are not reveals.
                    reset();
                    Panel band = new Panel(); band.definition = new Definition(true); band.conceal(true);
                    band.dispatchTouchEvent(new MotionEvent(MotionEvent.ACTION_DOWN));
                    band.dispatchTouchEvent(new MotionEvent(MotionEvent.ACTION_UP));
                    drain();
                    check(events.contains("click"), "status band tap became a reveal gesture: " + events);
                    check(!band.hiddenTouch, "status band tracked a reveal gesture");
                    // Fullscreen policy conceals it with the other panels.
                    reset();
                    mBandsHidden = true; band.conceal(true);
                    check(band.dispatchTouchEvent(new MotionEvent(MotionEvent.ACTION_DOWN)), "concealed band down escaped");
                    band.dispatchTouchEvent(new MotionEvent(MotionEvent.ACTION_UP));
                    drain();
                    mBandsHidden = false; band.conceal(false);
                    check(events.stream().noneMatch(e -> e.startsWith("control:")) && !events.contains("click"),
                            "concealed status band clicked its controls: " + events);
                    reset();
                    Panel panel = new Panel(); panel.handled = false;
                    check(!panel.dispatchTouchEvent(new MotionEvent(MotionEvent.ACTION_OUTSIDE)),
                            "outside event swallowed");
                    check(events.contains("edge:" + MotionEvent.ACTION_OUTSIDE), "outside event lost");
                }
                """);
    }
}
