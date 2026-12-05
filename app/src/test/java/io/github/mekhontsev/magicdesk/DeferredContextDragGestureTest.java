package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DeferredContextDragGestureTest {
    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("static " + RuntimeSourceFixture.nestedClass(
                "DeferredContextDragGesture", "DeferredContextDragGesture") + """
                @interface SuppressLint { String value(); }
                static class InputDevice { static final int SOURCE_MOUSE=1; }
                record MotionEvent(int getActionMasked, float getX, int source, int getButtonState) {
                    static final int ACTION_DOWN=0, ACTION_UP=1, ACTION_MOVE=2, ACTION_CANCEL=3, BUTTON_PRIMARY=1;
                    boolean isFromSource(int value) { return value == source; }
                    float getY() { return 0; }
                }
                static class ViewConfiguration {
                    static ViewConfiguration get(Object context) { return new ViewConfiguration(); }
                    int getScaledTouchSlop() { return 4; }
                }
                static class View {
                    interface OnTouchListener { boolean onTouch(View v, MotionEvent e); }
                    interface OnLongClickListener { boolean onLongClick(View v); }
                    OnTouchListener touch; OnLongClickListener hold;
                    boolean pressed;
                    boolean isPressed(){ return pressed; }
                    void setPressed(boolean value){ pressed=value; }
                    void cancelPendingInputEvents() {}
                    Object getContext() { return this; }
                    void setOnTouchListener(OnTouchListener t) { touch=t; }
                    void setOnLongClickListener(OnLongClickListener h) { hold=h; }
                    void cancelLongPress() {}
                    boolean send(int action, int x, int source, int buttons) {
                        return touch.onTouch(this,new MotionEvent(action,x,source,buttons));
                    }
                }
                public static void verify() {
                    var events=new ArrayList<String>(); var v=new View();
                    var gesture=new DeferredContextDragGesture(v,false,true,new DeferredContextDragGesture.Listener() {
                        public boolean onStartDrag(View target, MotionEvent e) { events.add("drag"); return true; }
                        public void onShowContextMenu(View target) { events.add("menu"); }
                        public boolean onTap(View target, MotionEvent e) { events.add("tap"); return true; }
                    });
                """ + scenario + "}");
    }

    @Test public void independentLongClickNeedsNoFuturePointerUp() throws Exception {
        verify("""
                check(v.hold.onLongClick(v) && events.equals(List.of("menu")),
                        "standalone long click claimed success without showing a menu");
                v.send(0,0,0,0); v.hold.onLongClick(v);
                check(events.size()==1, "touch hold showed the menu before release");
                v.send(1,0,0,0);
                check(events.equals(List.of("menu","menu")), "touch hold did not show exactly one menu");
                """);
    }

    @Test public void consumedPointerUpFinishesTheViewsPress() throws Exception {
        verify("""
                v.send(0,0,0,0); v.pressed=true;
                check(v.send(1,0,0,0) && events.equals(List.of("tap")), "tap not consumed");
                check(!v.pressed, "consumed up left the framework press active");
                """);
    }

    @Test public void rebindingCancelsOnlyTheOldItemsPointerSequence() throws Exception {
        verify("""
                v.send(0,0,0,0); v.pressed=true; v.hold.onLongClick(v);
                gesture.cancelForRebind(v);
                check(!v.pressed, "old row remains pressed");
                check(v.send(1,0,0,0) && events.isEmpty(), "old release fell through to replacement row");
                v.send(0,0,0,0); v.pressed=true;
                check(v.send(1,0,0,0) && !v.pressed && events.equals(List.of("tap")), "new tap lost");
                check(v.hold.onLongClick(v) && events.equals(List.of("tap","menu")), "independent menu lost");
                """);
    }

    @Test public void secondaryOrCancelledMotionCannotStartAPrimaryDrag() throws Exception {
        verify("""
                v.send(0,0,1,2); v.send(2,12,1,2); v.send(1,12,1,0);
                check(events.isEmpty(), "secondary mouse move started a drag");
                v.send(0,0,0,0); v.hold.onLongClick(v); v.send(3,0,0,0); v.send(2,12,0,0);
                check(events.isEmpty(), "cancelled gesture started a drag or showed a menu");
                v.send(0,0,1,1); v.send(2,12,1,1); v.send(1,12,1,0);
                check(events.equals(List.of("drag")), "primary drag was lost or ended in a tap");
                """);
    }
}
