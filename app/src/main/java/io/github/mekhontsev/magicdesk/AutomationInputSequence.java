package io.github.mekhontsev.magicdesk;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.Set;

/** Shared bounded input choreography; the sink owns addressing and protocol translation. */
final class AutomationInputSequence {
    interface PointerSink {
        default void validatePoint(float x, float y) { }
        void pointer(int action, float x, float y);
    }
    interface Sink extends KeyChord.Sink, PointerSink { }
    private AutomationInputSequence() { }

    static JSONObject gesture(final PointerSink sink, final JSONObject args) throws JSONException {
        final String type = args.getString("type");
        if (!Set.of("tap", "long_press", "swipe", "drag").contains(type)) {
            throw new IllegalArgumentException("unsupported gesture type");
        }
        final JSONArray points = args.getJSONArray("points");
        final boolean path = type.equals("swipe") || type.equals("drag");
        if (points.length() < (path ? 2 : 1) || points.length() > (path ? 32 : 1)) {
            throw new IllegalArgumentException("tap/long_press needs one point; swipe/drag needs 2 to 32");
        }
        final int[] xs = new int[points.length()], ys = new int[points.length()];
        for (int i = 0; i < points.length(); i++) {
            xs[i] = requiredInt(points.getJSONObject(i), "x", 32768);
            ys[i] = requiredInt(points.getJSONObject(i), "y", 32768);
            sink.validatePoint(xs[i], ys[i]);
        }
        final int duration = UiSelector.integer(args, "durationMillis",
                path ? 400 : type.equals("long_press") ? 600 : 0, 0, 5000);
        final int hold = type.equals("drag")
                ? UiSelector.integer(args, "holdMillis", 600, 0, 2000) : 0;
        float x = xs[0], y = ys[0];
        try {
            sink.pointer(MotionEvent.ACTION_DOWN, x, y);
            if (hold > 0) RuntimeDelays.pause(RuntimeDelays.Reason.INPUT_GESTURE, hold);
            if (path) {
                final long start = SystemClock.uptimeMillis();
                final int steps = Math.max(points.length() - 1, Math.max(1, (duration + 15) / 16));
                for (int step = 1; step <= steps; step++) {
                    final long remaining = start + (long) duration * step / steps - SystemClock.uptimeMillis();
                    if (remaining > 0) RuntimeDelays.pause(RuntimeDelays.Reason.INPUT_GESTURE, remaining);
                    final double position = (double) step * (points.length() - 1) / steps;
                    final int segment = Math.min((int) position, points.length() - 2);
                    final float fraction = (float) (position - segment);
                    x = xs[segment] + (xs[segment + 1] - xs[segment]) * fraction;
                    y = ys[segment] + (ys[segment + 1] - ys[segment]) * fraction;
                    sink.pointer(MotionEvent.ACTION_MOVE, x, y);
                }
            } else if (duration > 0) {
                RuntimeDelays.pause(RuntimeDelays.Reason.INPUT_GESTURE, duration);
            }
        } catch (RuntimeException | Error failure) {
            try { sink.pointer(MotionEvent.ACTION_CANCEL, x, y); }
            catch (RuntimeException | Error cleanup) { ResourceCleanup.combine(failure, cleanup); }
            throw failure;
        }
        sink.pointer(MotionEvent.ACTION_UP, x, y);
        return new JSONObject().put("injected", true).put("type", type);
    }

    static JSONObject keyChord(final KeyChord.Sink sink, final JSONObject args) throws JSONException {
        KeyChord.dispatch(sink, keyCodes(args.getJSONArray("keys")));
        return new JSONObject().put("injected", true);
    }

    static int[] keyCodes(final JSONArray names) throws JSONException {
        if (names.length() > KeyChord.MAX_KEYS) throw new IllegalArgumentException("keys needs 1 to 8 key codes");
        final int[] codes = new int[names.length()];
        for (int i = 0; i < codes.length; i++) {
            final String name = names.getString(i);
            codes[i] = KeyEvent.keyCodeFromString(name.startsWith("KEYCODE_") ? name : "KEYCODE_" + name);
            if (codes[i] == KeyEvent.KEYCODE_UNKNOWN) throw new IllegalArgumentException("unknown key code: " + name);
        }
        return codes;
    }

    private static int requiredInt(final JSONObject args, final String key, final int maximum) {
        final int value = UiSelector.integer(args, key, -1, 0, maximum);
        if (value < 0) throw new IllegalArgumentException(key + " is required");
        return value;
    }
}
