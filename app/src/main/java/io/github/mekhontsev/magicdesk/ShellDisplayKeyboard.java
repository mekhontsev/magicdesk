package io.github.mekhontsev.magicdesk;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

/** Privileged dispatch of a synthetic chord to an explicitly addressed input window. */
final class ShellDisplayKeyboard {
    private ShellDisplayKeyboard() { }

    static synchronized void send(int display, int[] codes) {
        if (display < 0) throw new IllegalArgumentException("missing target display");
        long down = SystemClock.uptimeMillis();
        KeyChord.dispatch((action, key, meta) -> {
            var event = new KeyEvent(down, SystemClock.uptimeMillis(), action, key, 0,
                    KeyEvent.normalizeMetaState(meta), KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                    KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD);
            try {
                // Wait for dispatch acceptance, not for the recipient to process the key.
                FrameworkRuntime.current().inputInjection().inject(display, event, 1);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException("Key injection failed", error); }
        }, codes);
    }

}
