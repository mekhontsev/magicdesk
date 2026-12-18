package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DisplayViewerLeaseTest {
    @Test public void detachCancelsHeldInputAndReleasesResourcesEvenAfterInjectionFailure() throws Exception {
        RuntimeSourceFixture.verify("""
                boolean mClosed;
                boolean mDiscardTouch;
                MotionEvent mTouch = new MotionEvent();
                final Map<Integer, KeyEvent> mKeys = new LinkedHashMap<>();
                final Display mPresentation = new Display();
                Surface mSurface = new Surface();
                final Owner mOwner = new Owner();
                final Object mDeath = new Object();
                final List<Integer> actions = new ArrayList<>();
                boolean failInput;
                int refuseAction = -1;
                void requireAttached() { if (mClosed) throw new IllegalStateException(); }
                static class MotionEvent {
                    static final int ACTION_DOWN=0, ACTION_UP=1, ACTION_MOVE=2, ACTION_CANCEL=3,
                            ACTION_POINTER_DOWN=5, ACTION_POINTER_UP=6;
                    int action;
                    boolean recycled;
                    static MotionEvent event(int action) { var e=new MotionEvent(); e.action=action; return e; }
                    static MotionEvent obtain(MotionEvent e) { return event(e.action); }
                    boolean isFromSource(int source) { return true; }
                    int getActionMasked() { return action; }
                    void setAction(int value) { action = value; }
                    void recycle() { recycled = true; }
                }
                static class KeyEvent {
                    static final int ACTION_DOWN=0, ACTION_UP = 1, FLAG_CANCELED = 32;
                    int action;
                    int getAction() { return action; }
                    int getKeyCode() { return 1; }
                    int getFlags() { return 0; }
                    static KeyEvent changeAction(KeyEvent event, int action) {
                        KeyEvent result = new KeyEvent(); result.action = action; return result;
                    }
                    static KeyEvent changeTimeRepeat(KeyEvent event, long time, int repeat, int flags) {
                        check((flags & FLAG_CANCELED) != 0, "key release not cancelled"); return event;
                    }
                }
                static class SystemClock { static long uptimeMillis() { return 100; } }
                static class Display { int detached; void close() { detached++; } }
                static class Surface { boolean released; void release() { released = true; } }
                static class Owner { int unlinked; void unlinkToDeath(Object death, int flags) { unlinked++; } }
                boolean inject(MotionEvent event) {
                    actions.add(event.action);
                    if (failInput) throw new IllegalStateException("source removed");
                    return event.action != refuseAction;
                }
                boolean inject(KeyEvent event) {
                    actions.add(event.action);
                    if (failInput) throw new IllegalStateException("source removed");
                    if (event.action != refuseAction) return true;
                    refuseAction = -1;
                    return false;
                }
                public static void verify() {
                    Fixture g = new Fixture();
                    g.mTouch = null;
                    check(g.motion(MotionEvent.event(0)), "down");
                    g.refuseAction = 2;
                    check(!g.motion(MotionEvent.event(2)), "move refused");
                    check(!g.motion(MotionEvent.event(1)), "old up dropped");
                    check(g.motion(MotionEvent.event(0)) && g.motion(MotionEvent.event(1)), "fresh gesture");
                    check(g.actions.equals(List.of(0, 2, 3, 0, 1)), "wrong gesture recovery: "+g.actions);
                    g.actions.clear();
                    check(g.key(new KeyEvent()), "key down");
                    g.refuseAction = 1;
                    var up = new KeyEvent(); up.action = 1;
                    check(!g.key(up) && g.mKeys.isEmpty(), "cancel refused key release");
                    check(g.actions.equals(List.of(0, 1, 1)), "wrong key recovery: "+g.actions);
                    g.actions.clear();
                    check(g.motion(MotionEvent.event(0)), "second down");
                    g.refuseAction = 3;
                    check(!g.motion(MotionEvent.event(3)) && g.mTouch != null, "retain refused cancel");
                    g.close();
                    check(g.actions.equals(List.of(0, 3, 3)), "close did not retry pending cancel");
                    Fixture blur = new Fixture();
                    blur.mKeys.put(1, new KeyEvent());
                    blur.releaseInput();
                    blur.releaseInput();
                    check(blur.actions.equals(List.of(3, 1)) && !blur.mClosed && !blur.mSurface.released,
                            "focus loss did not cancel exactly once without detaching");
                    check(blur.motion(MotionEvent.event(0)) && blur.key(new KeyEvent()), "could not resume input");
                    blur.close();
                    check(blur.actions.equals(List.of(3, 1, 0, 0, 3, 1)), "reused input lease lost state");
                    for (boolean failure : new boolean[]{false, true}) {
                        Fixture f = new Fixture();
                        f.failInput = failure;
                        f.mKeys.put(1, new KeyEvent());
                        f.mKeys.put(2, new KeyEvent());
                        MotionEvent touch = f.mTouch;
                        Surface surface = f.mSurface;
                        boolean thrown = false;
                        try { f.close(); } catch (IllegalStateException expected) { thrown = true; }
                        check(thrown == failure, "input error was lost");
                        check(f.actions.equals(List.of(3, 1, 1)), "not all held input was released");
                        check(f.mPresentation.detached == 1 && surface.released && touch.recycled,
                                "input failure skipped Surface cleanup");
                        check(f.mOwner.unlinked == 1 && f.mKeys.isEmpty(), "lease retained resources");
                        f.close();
                        check(f.mPresentation.detached == 1, "second close touched detached source");
                    }
                }
                """ + RuntimeSourceFixture.methods("ShellDisplayViewer", "motion", "key", "close", "releaseInput", "releaseKey")
                        .replace("android.view.InputDevice.SOURCE_CLASS_POINTER", "2"));
    }
}
