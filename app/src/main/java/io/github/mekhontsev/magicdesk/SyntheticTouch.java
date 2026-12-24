package io.github.mekhontsev.magicdesk;

import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.MotionEvent;

/** Single-contact event builder. Each input stream owns its sample storage. */
final class SyntheticTouch {
    private final MotionEvent.PointerProperties[] properties = {new MotionEvent.PointerProperties()};
    private final MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};

    SyntheticTouch() {
        properties[0].id = 0;
        // SOURCE_TOUCHSCREEN alone leaves the tool unknown to the receiving view.
        properties[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
        coords[0].size = 1;
    }

    MotionEvent obtain(long down, long now, int action, float x, float y, int modifiers) {
        coords[0].x = x;
        coords[0].y = y;
        coords[0].pressure = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL ? 0 : 1;
        return MotionEvent.obtain(down, now, action, 1, properties, coords, modifiers, 0, 1, 1,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
    }
}
