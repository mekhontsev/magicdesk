package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import static org.junit.Assert.*;

public final class TouchpadReleaseCursorTest {
    @Test public void onlyTheExplicitButtonRequestsPhoneFocus() throws Exception {
        String content = RuntimeSourceFixture.methods("MagicDeskTouchpadActivity", "createContent");
        assertTrue(content.contains("R.string.touchpad_release_cursor, view -> releaseCursor()"));
        String setup = RuntimeSourceFixture.methods("MagicDeskTouchpadActivity", "onCreate");
        assertTrue(setup.contains("FrameLayout.LayoutParams.MATCH_PARENT, false)"));
    }

    @Test public void raisesOwnTaskWithoutAnInputOrDesktopService() throws Exception {
        RuntimeSourceFixture.verify("""
                static class ActivityManager {
                    int calls, task = -1;
                    boolean denied;
                    void moveTaskToFront(int id, int flags) {
                        check(flags == 0, "must not also bring HOME to front");
                        calls++; task = id;
                        if (denied) throw new SecurityException();
                    }
                }
                ActivityManager manager = new ActivityManager();
                ActivityManager getSystemService(Class<ActivityManager> type) { return manager; }
                int getTaskId() { return 47; }
                static final String TAG = "Touchpad";
                static class R { static class string { static int touchpad_release_cursor_failed = 1; } }
                static class Log { static void w(String tag, String message, Throwable error) {} }
                static class Toast {
                    static final int LENGTH_SHORT = 0;
                    static int shown;
                    static Toast makeText(Fixture f, int message, int duration) {
                        check(message == R.string.touchpad_release_cursor_failed, "wrong message");
                        return new Toast();
                    }
                    void show() { shown++; }
                }
                public static void verify() {
                    Fixture f = new Fixture();
                    f.releaseCursor();
                    check(f.manager.calls == 1 && f.manager.task == 47 && Toast.shown == 0,
                            "must raise only the live touchpad task");
                    f.manager.denied = true;
                    f.releaseCursor();
                    check(f.manager.calls == 2 && Toast.shown == 1, "denial must not retry or go unnoticed");
                    f.manager = null;
                    f.releaseCursor();
                    check(Toast.shown == 2, "unavailable service must not claim success");
                }
                """ + RuntimeSourceFixture.methods("MagicDeskTouchpadActivity", "releaseCursor"));
    }
}
