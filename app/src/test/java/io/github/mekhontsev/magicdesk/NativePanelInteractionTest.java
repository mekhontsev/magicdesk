package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class NativePanelInteractionTest {
    private static void verifyEdgeInput(String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class ShellPanel { enum Edge {
                    TOP, BOTTOM, LEFT, RIGHT;
                    boolean vertical() { return this == LEFT || this == RIGHT; }
                } }
                static class InputDevice { static final int SOURCE_TOUCHSCREEN=1; }
                static class MotionEvent {
                    static final int ACTION_HOVER_ENTER=1,ACTION_HOVER_MOVE=2,ACTION_DOWN=3,ACTION_MOVE=4,
                        ACTION_UP=5,ACTION_HOVER_EXIT=6,ACTION_CANCEL=7,ACTION_OUTSIDE=8;
                    int action; float x,y,localX; boolean touch;
                    MotionEvent(int a,float x,float y,boolean t) {action=a;this.x=x;this.y=y;touch=t;}
                    MotionEvent(int a,float x,float y) {this(a,x,y,false);}
                    int getActionMasked(){return action;} float getRawX(){return x;} float getRawY(){return y;}
                    float getX(){return localX;} float getY(){return y;}
                    boolean isFromSource(int source){return touch;}
                }
                boolean mReleased, mTouchEdgeEnabled=true;
                int mTouchSlop=8;
                ShellPanel.Edge mTouchEdge;
                PointerEdgeRevealState mPointerState = new PointerEdgeRevealState();
                TouchEdgeRevealState mTouchState = new TouchEdgeRevealState();
                PointerEdgeRevealState.TimerAction last = PointerEdgeRevealState.TimerAction.NONE;
                boolean contains(float x,float y){return x>=0 && x<50 || x>=100 && x<150;}
                String mPointerPanel;
                void applyPresentation() {}
                void cancelTimers() {}
                void send(MotionEvent event) {
                    onEdgeInput(event.x < 100 ? "top" : "dock", event.x < 100 ? ShellPanel.Edge.TOP
                            : ShellPanel.Edge.BOTTOM, contains(event.x,event.y),event);
                }
                void applyTimerAction(PointerEdgeRevealState.TimerAction action){last=action;}
                void applyTouchAction(TouchEdgeRevealState.Action action,boolean afterDispatch){}
                static class OutsideTouch {
                """ + RuntimeSourceFixture.methods("OutsideTouch", "hasLocation") + """
                }
                public static void verify() {
                """ + scenario + "}\n" + RuntimeSourceFixture.methods("DesktopTaskbarRevealController",
                        "onEdgeInput", "clearPointerPanel", "handleTouchEdgeInput", "gestureX", "gestureY"),
                "PointerEdgeRevealState", "TouchEdgeRevealState");
    }

    @Test public void siblingOutsideTouchDoesNotDismissRevealOrStartPointerDwell() throws Exception {
        verifyEdgeInput("""
                    Fixture f=new Fixture(); f.mPointerState.setArmed(true); f.mTouchState.setArmed(true);
                    f.mTouchState.reveal();
                    f.send(new MotionEvent(MotionEvent.ACTION_OUTSIDE,110,0,true));
                    check(f.mTouchState.isRevealed(),"sibling notification dismissed reveal");
                    check(f.last==PointerEdgeRevealState.TimerAction.NONE,"touch armed pointer dwell");
                    check(!f.mPointerState.onRevealTimeout(),"touch created pointer reveal state");
                    f.send(new MotionEvent(MotionEvent.ACTION_OUTSIDE,75,0,true));
                    check(!f.mTouchState.isRevealed(),"gap touch failed to dismiss");
                    f.send(new MotionEvent(MotionEvent.ACTION_OUTSIDE,110,0,false));
                    check(!f.mPointerState.onRevealTimeout(),"sibling outside mouse notification armed dwell");
                    f.send(new MotionEvent(MotionEvent.ACTION_HOVER_ENTER,110,0));
                    check(f.mPointerState.onRevealTimeout(),"direct mouse entry no longer reveals");
                """);
    }

    @Test public void redactedGameClickIsNotPointerEntryAtTheTopLeftCorner() throws Exception {
        verifyEdgeInput("""
                    for (boolean phone : new boolean[]{true,false}) {
                        Fixture f=new Fixture(); f.mTouchEdgeEnabled=phone;
                        f.mPointerState.setArmed(true); f.mTouchState.setArmed(phone);
                        MotionEvent outside=new MotionEvent(MotionEvent.ACTION_OUTSIDE,0,0,phone);
                        f.send(outside);
                        check(!f.mPointerState.onRevealTimeout(),"foreign click revealed hidden panels");
                        f.send(new MotionEvent(MotionEvent.ACTION_HOVER_ENTER,0,0));
                        f.send(outside);
                        check(!f.mPointerState.onRevealTimeout(),"foreign click kept stale dwell alive");
                        f.send(new MotionEvent(MotionEvent.ACTION_HOVER_ENTER,0,0));
                        check(f.mPointerState.onRevealTimeout(),"genuine corner hover failed");
                        f.mTouchState.reveal();
                        MotionEvent sibling=new MotionEvent(MotionEvent.ACTION_OUTSIDE,0,0,phone);
                        sibling.localX=-100;
                        f.send(sibling);
                        check(f.mTouchState.isRevealed(),"located sibling click at origin dismissed");
                        f.send(outside);
                        check(!f.mTouchState.isRevealed() && f.mPointerState.onHideTimeout(),
                            "foreign click must dismiss both transient reveals");
                    }
                """);
    }

    @Test public void onlyAttachedPanelInputRegionsCountAsLocatedSiblingHits() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Position {int left,top; Position(int l,int t){left=l;top=t;}}
                static class NativePanel {
                    Position applied; boolean added=true;
                    NativePanel(int x,int y) { applied=new Position(x,y); }
                    boolean containsLocal(float x,float y){return x>=0 && x<50 && y>=0 && y<30;}
                }
                Map<String, NativePanel> mPanels=Map.of("top",new NativePanel(100,200),"dock",new NativePanel(200,860));
                public static void verify() {
                    Fixture f=new Fixture();
                    check(f.containsInput(100,200),"top input missing");
                    check(f.containsInput(249.9f,889.9f),"fractional dock interior lost");
                    check(!f.containsInput(250,880) && !f.containsInput(120,230),"half-open edge included");
                    check(!f.containsInput(175,400),"gap included");
                    f.mPanels.get("top").added=false;
                    check(!f.containsInput(100,200),"detached window retained input");
                }
                """ + RuntimeSourceFixture.methods("DesktopChromeActivity", "containsInput"));
    }

    @Test public void popupInteractionOwnersUseIndependentDefensivelyCopiedRectangles() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Rect {
                    int left, top, right, bottom;
                    Rect(int l, int t, int r, int b) { left=l; top=t; right=r; bottom=b; }
                    Rect(Rect r) { this(r.left,r.top,r.right,r.bottom); }
                    boolean contains(int x,int y) { return x>=left && x<right && y>=top && y<bottom; }
                }
                List<Rect> mInteractionOwnerBounds = List.of();
                public static void verify() {
                    Fixture f = new Fixture();
                    Rect first = new Rect(10,20,100,50), second = new Rect(200,20,300,50);
                    f.setInteractionOwnerBounds(List.of(first,second));
                    first.left=1000;
                    check(f.interactionOwnerContains(50,30), "caller mutated retained bounds");
                    check(f.interactionOwnerContains(250,30), "second panel lost");
                    check(!f.interactionOwnerContains(150,30), "empty gap became owner input");
                    check(!f.interactionOwnerContains(100,30), "half-open edge became input");
                    f.setInteractionOwnerBounds(null);
                    check(!f.interactionOwnerContains(50,30), "cleared owner retained input");
                }
                """ + RuntimeSourceFixture.methods("DesktopPanelWindowController",
                        "setInteractionOwnerBounds", "interactionOwnerContains"));
    }

    @Test public void allEdgesMapInwardSwipesToTheExistingTouchRevealState() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class ShellPanel { enum Edge {
                    TOP, BOTTOM, LEFT, RIGHT;
                    boolean vertical() { return this == LEFT || this == RIGHT; }
                } }
                public static void verify() {
                    for (var edge : ShellPanel.Edge.values()) {
                        float x=100,y=200;
                        float dx=edge==ShellPanel.Edge.LEFT?20:edge==ShellPanel.Edge.RIGHT?-20:0;
                        float dy=edge==ShellPanel.Edge.TOP?20:edge==ShellPanel.Edge.BOTTOM?-20:0;
                        TouchEdgeRevealState state = new TouchEdgeRevealState();
                        state.setArmed(true);
                        state.onDown(gestureX(edge,x,y),gestureY(edge,x,y));
                        check(state.onMove(gestureX(edge,x-dx,y-dy),gestureY(edge,x-dx,y-dy),8)
                            == TouchEdgeRevealState.Action.NONE, "outward swipe reveals " + edge);
                        check(state.onMove(gestureX(edge,x+dx,y+dy),gestureY(edge,x+dx,y+dy),8)
                            == TouchEdgeRevealState.Action.REVEAL, "inward swipe failed " + edge);
                        check(state.isRevealed(), "missing reveal state");
                    }
                }
                """ + RuntimeSourceFixture.methods("DesktopTaskbarRevealController", "gestureX", "gestureY"),
                "TouchEdgeRevealState");
    }

    @Test public void clickAfterHoverExitDoesNotRequireASecondExitToHide() throws Exception {
        verifyEdgeInput("""
                    Fixture f=new Fixture(); f.mPointerState.setArmed(true);
                    f.send(new MotionEvent(MotionEvent.ACTION_HOVER_ENTER,110,0));
                    check(f.mPointerState.onRevealTimeout(),"dock not revealed");
                    f.send(new MotionEvent(MotionEvent.ACTION_HOVER_EXIT,110,0));
                    f.send(new MotionEvent(MotionEvent.ACTION_DOWN,110,0));
                    check(!f.mPointerState.onHideTimeout(),"dock hid during press");
                    f.send(new MotionEvent(MotionEvent.ACTION_UP,110,0));
                    check(f.mPointerState.onHideTimeout(),"dock stuck after focus transfer");
                """);
    }

    @Test public void eachEdgeRequiresItsOwnDwellAndIgnoresExitsFromSiblings() throws Exception {
        verifyEdgeInput("""
                    Fixture f=new Fixture(); f.mPointerState.setArmed(true);
                    f.send(new MotionEvent(MotionEvent.ACTION_HOVER_ENTER,20,0));
                    check(f.last==PointerEdgeRevealState.TimerAction.START_REVEAL,"edge did not arm");
                    f.send(new MotionEvent(MotionEvent.ACTION_HOVER_MOVE,75,0));
                    check(f.last==PointerEdgeRevealState.TimerAction.CANCEL_REVEAL,"gap kept dwell armed");
                    f.send(new MotionEvent(MotionEvent.ACTION_HOVER_ENTER,110,0));
                    check(f.mPointerState.onRevealTimeout() && "dock".equals(f.mPointerPanel),"wrong panel revealed");
                    f.send(new MotionEvent(MotionEvent.ACTION_HOVER_ENTER,20,0));
                    check(!f.mPointerState.isRevealed(),"sibling inherited previous reveal");
                    f.send(new MotionEvent(MotionEvent.ACTION_HOVER_EXIT,110,0));
                    check(f.mPointerState.onRevealTimeout() && "top".equals(f.mPointerPanel),"late dock exit cancelled top dwell");
                    f.send(new MotionEvent(MotionEvent.ACTION_HOVER_EXIT,20,0));
                    check(f.last==PointerEdgeRevealState.TimerAction.START_HIDE,"interior exit did not hide");
                    f.send(new MotionEvent(MotionEvent.ACTION_HOVER_ENTER,20,0));
                    check(f.last==PointerEdgeRevealState.TimerAction.CANCEL_HIDE,"reentry did not retain panel");
                    f.send(new MotionEvent(MotionEvent.ACTION_OUTSIDE,75,0));
                    check(f.mPointerState.onHideTimeout(),"outside gap did not dismiss");
                """);
    }
}
