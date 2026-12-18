package io.github.mekhontsev.magicdesk;

import android.os.RemoteException;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;

/** Recreate ordinary application input, never a guest-supplied Android InputEvent. */
final class AndroidWindowInput {
    private final IDisplayViewer viewer;
    private final VirtualDisplaySpec size;
    private final long[] keys = new long[KeyEvent.KEYCODE_NUMPAD_RIGHT_PAREN + 1];
    private int modifiers;
    private volatile long gesture;
    private boolean hover;
    private final MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
    private final MotionEvent.PointerProperties[] properties = {new MotionEvent.PointerProperties()};

    AndroidWindowInput(IDisplayViewer viewer, VirtualDisplaySpec size) {
        this.viewer = viewer;
        this.size = size;
        properties[0].id = 0;
        properties[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
    }

    void blur() throws RemoteException {
        if (hover) mouse(MotionEvent.ACTION_HOVER_EXIT, 0, 0, 0);
        gesture = 0;
        modifiers = 0;
        java.util.Arrays.fill(keys, 0);
        viewer.releaseInput();
    }

    long gesture() { return gesture; }

    void releaseKeys() throws RemoteException {
        for (int key = 0; key < keys.length; key++)
            if (keys[key] != 0) sendKey(key, 0, false);
    }

    static boolean permitted(int key, int modifiers) {
        if (key == KeyEvent.KEYCODE_TAB && (modifiers & (KeyEvent.META_ALT_LEFT_ON | KeyEvent.META_ALT_RIGHT_ON)) != 0)
            return false;
        return key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_PLUS
                || key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_DPAD_CENTER
                || key >= KeyEvent.KEYCODE_A && key <= KeyEvent.KEYCODE_SPACE
                || key >= KeyEvent.KEYCODE_ENTER && key <= KeyEvent.KEYCODE_SLASH
                || key == KeyEvent.KEYCODE_PAGE_UP || key == KeyEvent.KEYCODE_PAGE_DOWN
                || key >= KeyEvent.KEYCODE_ESCAPE && key <= KeyEvent.KEYCODE_SCROLL_LOCK
                || key >= KeyEvent.KEYCODE_MOVE_HOME && key <= KeyEvent.KEYCODE_INSERT
                || key >= KeyEvent.KEYCODE_F1 && key <= KeyEvent.KEYCODE_NUMPAD_RIGHT_PAREN;
    }

    void key(int scan, boolean down) throws RemoteException {
        int key = AndroidWindowFrames.androidKey(scan);
        if (key <= 0 || key >= keys.length || (down ? !permitted(key, modifiers) : keys[key] == 0)) return;
        sendKey(key, scan, down);
    }

    private void sendKey(int key, int scan, boolean down) throws RemoteException {
        long now = SystemClock.uptimeMillis();
        int repeat = down && keys[key] != 0 ? 1 : 0;
        if (down && repeat == 0) keys[key] = now;
        if (down) modifiers |= KeyChord.modifier(key);
        else modifiers &= ~KeyChord.modifier(key);
        boolean accepted = viewer.key(new KeyEvent(keys[key], now, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP,
                key, repeat, KeyEvent.normalizeMetaState(modifiers), KeyCharacterMap.VIRTUAL_KEYBOARD, scan,
                0, InputDevice.SOURCE_KEYBOARD));
        if (!down || (!accepted && repeat == 0)) {
            keys[key] = 0;
            modifiers &= ~KeyChord.modifier(key);
        }
    }

    void pointer(int action, int x, int y) throws RemoteException {
        if (action == 4) {
            if (hover) mouse(MotionEvent.ACTION_HOVER_EXIT, x, y, 0);
            return;
        }
        if (action == 0 && gesture == 0 && inside(x, y)) {
            mouse(hover ? MotionEvent.ACTION_HOVER_MOVE : MotionEvent.ACTION_HOVER_ENTER, x, y, 0);
            return;
        }
        // A primary click is a touch stream, not a second Android system cursor.
        long now = SystemClock.uptimeMillis();
        int masked;
        if (action == 1 && gesture == 0 && inside(x, y)) {
            if (hover) mouse(MotionEvent.ACTION_HOVER_EXIT, x, y, 0);
            gesture = now;
            masked = MotionEvent.ACTION_DOWN;
        } else if (gesture != 0 && (action == 2 || action == 3)) {
            masked = action == 2 ? MotionEvent.ACTION_MOVE : MotionEvent.ACTION_UP;
        } else return;
        var event = MotionEvent.obtain(gesture, now, masked, Math.max(0, Math.min(x, size.width - 1)),
                Math.max(0, Math.min(y, size.height - 1)), KeyEvent.normalizeMetaState(modifiers));
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try { if (!viewer.motion(event) || action == 3) gesture = 0; }
        finally { event.recycle(); }
    }

    void scroll(int delta, int x, int y) throws RemoteException {
        if (inside(x, y) && delta != 0) mouse(MotionEvent.ACTION_SCROLL, x, y, Math.max(-12, Math.min(12, delta / 120f)));
    }

    private boolean inside(int x, int y) { return x >= 0 && y >= 0 && x < size.width && y < size.height; }

    private void mouse(int action, int x, int y, float wheel) throws RemoteException {
        if (action == MotionEvent.ACTION_HOVER_EXIT) hover = false;
        else {
            coords[0].x = x;
            coords[0].y = y;
        }
        coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, wheel);
        long now = SystemClock.uptimeMillis();
        var event = MotionEvent.obtain(now, now, action, 1, properties, coords, KeyEvent.normalizeMetaState(modifiers),
                0, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try { if (viewer.motion(event) && action == MotionEvent.ACTION_HOVER_ENTER) hover = true; }
        finally { event.recycle(); }
    }
}
