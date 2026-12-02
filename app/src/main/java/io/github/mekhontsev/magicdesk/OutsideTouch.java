package io.github.mekhontsev.magicdesk;

import android.view.MotionEvent;

final class OutsideTouch {
    private OutsideTouch() {}

    static boolean hasLocation(MotionEvent event) {
        // Android clears both coordinate spaces for cross-UID ACTION_OUTSIDE.
        // A real click at the display origin can still be located relative to a sibling window.
        return event.getRawX() != 0 || event.getRawY() != 0 || event.getX() != 0 || event.getY() != 0;
    }
}
