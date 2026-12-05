package io.github.mekhontsev.magicdesk;

import android.view.KeyEvent;

/** Ordered key presses with matching releases, independent of the target input transport. */
final class KeyChord {
    interface Sink { void key(int action, int key, int meta); }
    static final int MAX_KEYS = 8;
    private KeyChord() { }

    static void dispatch(Sink sink, int[] keys) {
        if (keys == null || keys.length < 1 || keys.length > MAX_KEYS)
            throw new IllegalArgumentException("keys needs 1 to 8 key codes");
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] <= KeyEvent.KEYCODE_UNKNOWN)
                throw new IllegalArgumentException("unknown key code: " + keys[i]);
            for (int j = 0; j < i; j++)
                if (keys[i] == keys[j]) throw new IllegalArgumentException("duplicate key code: " + keys[i]);
        }
        int pressed = 0, meta = 0;
        Throwable failure = null;
        try {
            for (final int key : keys) {
                meta |= modifier(key);
                // Include a possibly rejected down in cleanup: dispatch acknowledgement can be lost.
                pressed++;
                sink.key(KeyEvent.ACTION_DOWN, key, meta);
            }
        } catch (RuntimeException | Error error) {
            failure = error;
        }
        while (pressed > 0) {
            final int key = keys[--pressed];
            meta &= ~modifier(key);
            try { sink.key(KeyEvent.ACTION_UP, key, meta); }
            catch (RuntimeException | Error error) { failure = ResourceCleanup.combine(failure, error); }
        }
        ResourceCleanup.rethrowUnchecked(failure);
    }

    private static int modifier(final int key) {
        return switch (key) {
            case KeyEvent.KEYCODE_CTRL_LEFT -> KeyEvent.META_CTRL_LEFT_ON;
            case KeyEvent.KEYCODE_CTRL_RIGHT -> KeyEvent.META_CTRL_RIGHT_ON;
            case KeyEvent.KEYCODE_ALT_LEFT -> KeyEvent.META_ALT_LEFT_ON;
            case KeyEvent.KEYCODE_ALT_RIGHT -> KeyEvent.META_ALT_RIGHT_ON;
            case KeyEvent.KEYCODE_SHIFT_LEFT -> KeyEvent.META_SHIFT_LEFT_ON;
            case KeyEvent.KEYCODE_SHIFT_RIGHT -> KeyEvent.META_SHIFT_RIGHT_ON;
            case KeyEvent.KEYCODE_META_LEFT -> KeyEvent.META_META_LEFT_ON;
            case KeyEvent.KEYCODE_META_RIGHT -> KeyEvent.META_META_RIGHT_ON;
            default -> 0;
        };
    }
}
