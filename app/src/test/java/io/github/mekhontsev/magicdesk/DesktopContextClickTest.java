package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopContextClickTest {
    @Test public void hoverExitCannotClaimANewPress() throws Exception {
        verify("""
                generic(10, 700, 2);
                touch(0, 100, 2);
                generic(11, 100, 2);
                generic(12, 100, 0);
                check(clicks.isEmpty(), "released before touch sequence ended");
                touch(1, 120, 0);
                check(clicks.equals(List.of(100)), "click belongs to press, not hover or release: " + clicks);
                """);
    }

    @Test public void cancellationAndGenericButtonClicksRemainIndependent() throws Exception {
        verify("""
                touch(0, 200, 2);
                touch(3, 201, 0);
                check(!touch(0, 202, 1), "primary press consumed");
                generic(11, 300, 2);
                generic(3, 310, 0);
                generic(11, 400, 2);
                generic(12, 420, 0);
                touch(0, 600, 2);
                touch(0, 800, 2);
                touch(1, 810, 0);
                check(clicks.equals(List.of(400, 800)), "stale or duplicate click: " + clicks);
                """);
    }

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("""
                static class InputDevice { static final int SOURCE_MOUSE = 1; }
                record MotionEvent(int action, int x, int buttons) {
                    static final int ACTION_DOWN=0, ACTION_UP=1, ACTION_MOVE=2, ACTION_CANCEL=3,
                            ACTION_HOVER_MOVE=7, ACTION_HOVER_ENTER=9, ACTION_HOVER_EXIT=10,
                            ACTION_BUTTON_PRESS=11, ACTION_BUTTON_RELEASE=12, BUTTON_SECONDARY=2;
                    int getActionMasked() { return action; }
                    boolean isFromSource(int source) { return true; }
                    int getButtonState() { return buttons; }
                    int getActionButton() { return action == 11 || action == 12 ? 2 : 0; }
                    float getRawX() { return x; }
                    float getRawY() { return 0; }
                    float getX() { return 0; }
                    float getY() { return 0; }
                }
                final Fixture mActivity = this;
                boolean isDesktopShell() { return true; }
                boolean hasVisiblePanel() { return false; }
                void captureInteractionStackForPanel() {}
                void handleSecondaryClick(float x,float y) { clicks.add((int)x); }
                final List<Integer> clicks = new ArrayList<>();
                ContextPress mContextPress = ContextPress.NONE;
                float mContextClickX, mContextClickY;
                boolean touch(int a,int x,int b) { return handleTouchEvent(new MotionEvent(a,x,b)); }
                void generic(int a,int x,int b) { handleGenericMotionEvent(new MotionEvent(a,x,b)); }
                public static void verify() { new Fixture().run(); }
                void run() {
                """ + scenario + "}\n"
                + RuntimeSourceFixture.nestedClass("DesktopInputController", "ContextPress")
                + RuntimeSourceFixture.methods("DesktopInputController",
                "handleTouchEvent", "handleGenericMotionEvent",
                "hasContextButtonState", "isContextActionButton", "beginContextButtonSequence",
                "completeContextButtonClick", "cancelContextPress"));
    }
}
