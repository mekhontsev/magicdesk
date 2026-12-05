package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import android.view.MotionEvent;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class AutomationInputSequenceTest {
    private static JSONObject tap() throws Exception {
        return new JSONObject().put("type", "tap").put("points", new JSONArray()
                .put(new JSONObject().put("x", 1).put("y", 2)));
    }

    @Test public void cancellationAfterUncertainPressPreservesTransportFailure() throws Exception {
        var actions = new ArrayList<Integer>();
        var down = new IllegalStateException("lost acknowledgement");
        var cancel = new IllegalStateException("cancel rejected");
        var args = tap();
        assertSame(down, assertThrows(IllegalStateException.class, () ->
                AutomationInputSequence.gesture((action, x, y) -> {
                    actions.add(action);
                    throw action == MotionEvent.ACTION_DOWN ? down : cancel;
                }, args)));
        assertArrayEquals(new Throwable[]{cancel}, down.getSuppressed());
        assertEquals(List.of(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), actions);
    }

    @Test public void rejectedReleaseDoesNotSendASecondTerminalEvent() throws Exception {
        var actions = new ArrayList<Integer>();
        var up = new IllegalStateException("release rejected");
        var args = tap();
        assertSame(up, assertThrows(IllegalStateException.class, () ->
                AutomationInputSequence.gesture((action, x, y) -> {
                    actions.add(action);
                    if (action == MotionEvent.ACTION_UP) throw up;
                }, args)));
        assertEquals(List.of(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), actions);
    }
}
