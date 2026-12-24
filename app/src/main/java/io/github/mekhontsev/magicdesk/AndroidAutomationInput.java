package io.github.mekhontsev.magicdesk;

import android.app.UiAutomation;
import android.os.SystemClock;
import android.view.MotionEvent;
import org.json.JSONException;
import org.json.JSONObject;

/** Android display adapter for the common input transaction. */
final class AndroidAutomationInput {
    static JSONObject gesture(UiAutomation automation, JSONObject args) throws JSONException {
        int display = display(args);
        return AutomationInputSequence.gesture(sink(automation, display), args).put("displayId", display);
    }
    private static int display(JSONObject args) {
        int display = UiSelector.integer(args, "displayId", -1, 0, Integer.MAX_VALUE);
        if (display < 0) throw new IllegalArgumentException("displayId is required");
        return display;
    }
    private static AutomationInputSequence.PointerSink sink(UiAutomation automation, int display) {
        long down = SystemClock.uptimeMillis();
        SyntheticTouch touch = new SyntheticTouch();
        return (action, x, y) -> {
            MotionEvent event = touch.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
            try { FrameworkUiAutomationApi.inject(automation, event, display); }
            finally { event.recycle(); }
        };
    }
    private AndroidAutomationInput() { }
}
