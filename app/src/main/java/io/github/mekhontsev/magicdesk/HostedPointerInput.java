package io.github.mekhontsev.magicdesk;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/** Android pointer semantics; output coordinates and buttons are protocol-independent. */
final class HostedPointerInput {
    private static final HostedSurfaceOutput.Button[] BUTTONS = HostedSurfaceOutput.Button.values();
    private final View view;
    private final float slopSquared, horizontalFactor, verticalFactor;
    private final Runnable longPress = this::longPress;
    private final HostedDirectInput direct = new HostedDirectInput();
    private final long[] observed = new long[32];
    private final int[] observedDevices = new int[observed.length];
    private int observedCount;
    private HostedSurfaceOutput output;
    private HostedViewport viewport = HostedViewport.EMPTY;
    private float x = .5f, y = .5f, startX, startY, previousX, previousY;
    private int buttons, physicalButtons;
    private long dispatchEpoch;
    private boolean contact, pendingTap, syntheticButton, scrolling, relative, windowGesture;

    HostedPointerInput(View view) {
        this.view = view;
        ViewConfiguration config = ViewConfiguration.get(view.getContext());
        slopSquared = (float) config.getScaledTouchSlop() * config.getScaledTouchSlop();
        horizontalFactor = Math.max(1, config.getScaledHorizontalScrollFactor());
        verticalFactor = Math.max(1, config.getScaledVerticalScrollFactor());
    }

    void bind(HostedSurfaceOutput next) {
        try { release(); }
        finally { output = null; }
        output = next;
    }
    void viewport(HostedViewport next) {
        if (!viewport.equals(next) && !windowGesture) release();
        viewport = next;
    }
    boolean dragging() { return (buttons & MotionEvent.BUTTON_PRIMARY) != 0 || direct.dragging(); }
    boolean navigationHeld() { return (buttons & (MotionEvent.BUTTON_BACK | MotionEvent.BUTTON_FORWARD)) != 0; }

    /** The host now tracks raw display coordinates until the window gesture releases the button. */
    void windowGesture() { windowGesture = true; view.removeCallbacks(longPress); }

    void release() {
        var recipient = output;
        int held = buttons;
        float atX = x, atY = y;
        dispatchEpoch++;
        buttons = physicalButtons = 0;
        syntheticButton = false;
        forget();
        Throwable failure = null;
        try { direct.cancel(recipient); }
        catch (RuntimeException | Error e) { failure = e; }
        if (held != 0 && recipient != null) for (var button : BUTTONS) {
            if ((held & mask(button)) == 0) continue;
            try { recipient.button(atX, atY, button, false); }
            catch (RuntimeException | Error e) { failure = ResourceCleanup.combine(failure, e); }
        }
        ResourceCleanup.rethrowUnchecked(failure);
    }

    /** Android drag-and-drop now owns the pressed button and its eventual release. */
    void handoff() {
        dispatchEpoch++;
        direct.forget();
        forget();
        buttons = physicalButtons = 0;
        syntheticButton = false;
    }

    /** Android duplicates these pointer buttons as keys directed at keyboard focus, not the pointer target. */
    static boolean navigationKey(KeyEvent event) {
        return (event.isFromSource(InputDevice.SOURCE_MOUSE)
                || event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE))
                && (event.getAction() == KeyEvent.ACTION_DOWN || event.getAction() == KeyEvent.ACTION_UP)
                && (event.getKeyCode() == KeyEvent.KEYCODE_BACK || event.getKeyCode() == KeyEvent.KEYCODE_FORWARD);
    }

    private void forget() {
        windowGesture = false;
        view.removeCallbacks(longPress);
        contact = pendingTap = scrolling = false;
    }

    private void longPress() {
        if (!contact || !pendingTap || relative || output == null) return;
        pendingTap = false;
        anchor(startX, startY);
        syntheticButton = true;
        updateButtons();
    }

    boolean captured(MotionEvent event, long serial) {
        if (serial == 0 || output == null || !viewport.available()) return false;
        observe(event, "captured");
        // Captured touchpads deliver contact positions, not mouse deltas.
        if (event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) return pointerEvent(event, serial);
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) { release(); return true; }
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE) {
            if (!relativeBatch(event, serial, false)) return true;
        }
        if (action == MotionEvent.ACTION_SCROLL)
            output.scroll(x, y, event.getAxisValue(MotionEvent.AXIS_HSCROLL), event.getAxisValue(MotionEvent.AXIS_VSCROLL));
        physicalButtons = event.getButtonState();
        updateButtons();
        return true;
    }

    // A reply to any sample can retire the entire stream, including its button state.
    private boolean relativeBatch(MotionEvent event, long serial, boolean contacts) {
        long dispatch = dispatchEpoch;
        int history = event.getHistorySize();
        for (int i = 0; i <= history; i++) {
            float px = i == history ? event.getX() : event.getHistoricalX(0, i);
            float py = i == history ? event.getY() : event.getHistoricalY(0, i);
            float dx = px, dy = py;
            if (contacts) {
                if (!Float.isFinite(px) || !Float.isFinite(py)) continue;
                checkTap(px, py);
                dx -= previousX; dy -= previousY;
                previousX = px; previousY = py;
            }
            if ((dx == 0 && dy == 0) || !Float.isFinite(dx) || !Float.isFinite(dy)) continue;
            output.relative(serial, dx / viewport.width(), dy / viewport.height());
            if (dispatchEpoch != dispatch) return false;
        }
        return true;
    }

    boolean event(MotionEvent event) {
        if (output == null || !viewport.available()) return false;
        return pointerEvent(event, 0);
    }

    private boolean pointerEvent(MotionEvent event, long captureSerial) {
        if (direct.event(event, output, viewport)) return true;
        int action = event.getActionMasked();
        boolean classified = event.getClassification() == MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE;
        boolean finger = event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER;
        boolean touchpad = event.isFromSource(InputDevice.SOURCE_TOUCHPAD);
        boolean mouse = event.isFromSource(InputDevice.SOURCE_MOUSE)
                || event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE;
        boolean rawPad = touchpad && !mouse;
        if (captureSerial == 0)
            observe(event, classified ? "scroll" : finger ? rawPad ? "touchpad" : "touch" : "pointer");

        if (action == MotionEvent.ACTION_CANCEL) { release(); return true; }
        if (action == MotionEvent.ACTION_SCROLL) {
            cancelTouch();
            if (!rawPad) anchor(event.getX(), event.getY());
            physicalButtons = event.getButtonState();
            contact = physicalButtons != 0;
            boolean edge = updateButtons();
            float h = event.getAxisValue(MotionEvent.AXIS_HSCROLL), v = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (h != 0 || v != 0) output.scroll(x, y, h, v);
            else if (!edge && !rawPad) output.pointer(x, y);
            return true;
        }
        if (action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_HOVER_ENTER
                || action == MotionEvent.ACTION_HOVER_EXIT) {
            // HOVER_EXIT can carry a pressed button before DOWN; hover does not own button edges.
            if (!rawPad) position(event.getX(), event.getY());
            return true;
        }
        if (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) {
            pendingTap = syntheticButton = false;
            view.removeCallbacks(longPress);
            if (!rawPad) anchor(event.getX(), event.getY());
            physicalButtons = event.getButtonState();
            if (action == MotionEvent.ACTION_BUTTON_PRESS) contact = true;
            if (!updateButtons() && !rawPad) output.pointer(x, y);
            return true;
        }
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE
                && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_POINTER_DOWN
                && action != MotionEvent.ACTION_POINTER_UP) return false;

        if (action == MotionEvent.ACTION_DOWN) {
            // Android DOWN/UP cover only the first three mouse buttons. Side buttons can remain held.
            if (mouse && !finger) { direct.cancel(output); cancelTouch(); }
            else release();
            contact = true;
            relative = rawPad;
            startX = previousX = event.getX();
            startY = previousY = event.getY();
            if (!relative) anchor(startX, startY);
            physicalButtons = event.getButtonState();
            pendingTap = finger && physicalButtons == 0 && !classified;
            syntheticButton = !finger && !mouse && !classified;
            if (!updateButtons() && !relative) output.pointer(x, y);
            if (pendingTap && !relative) view.postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
            if (!classified) return true;
        }
        // Focus loss, Surface replacement and drag handoff invalidate the rest of a contact stream.
        if (!contact) return true;
        physicalButtons = event.getButtonState();
        if (mouse && !finger && !classified && !scrolling) {
            anchor(event.getX(), event.getY());
            if (!updateButtons()) output.pointer(x, y);
            if (action == MotionEvent.ACTION_UP) forget();
            return true;
        }
        if (classified || (finger && event.getPointerCount() > 1 && physicalButtons == 0)) {
            pendingTap = syntheticButton = false;
            view.removeCallbacks(longPress);
            updateButtons();
            float cx = centroid(event, true), cy = centroid(event, false);
            if (classified) {
                // These axes are per-sample pixel deltas; batched history must not be dropped.
                for (int i = 0; i < event.getHistorySize(); i++)
                    scrollPixels(event.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, i),
                            event.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, i));
                scrollPixels(event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE),
                        event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE));
            } else if (scrolling && action == MotionEvent.ACTION_MOVE) {
                scrollPixels(previousX - cx, previousY - cy);
            }
            // Rebase when fingers arrive/leave; lifting one must neither jump nor resume a drag.
            previousX = cx; previousY = cy;
            scrolling = true;
        } else if (!scrolling) {
            if (relative && captureSerial != 0) {
                if (!relativeBatch(event, captureSerial, true)) return true;
            } else moveContact(event);
            updateButtons();
        }
        if (action == MotionEvent.ACTION_UP) {
            boolean tap = pendingTap && !scrolling;
            if (tap) { syntheticButton = true; updateButtons(); }
            release();
            if (tap) view.performClick();
        }
        return true;
    }

    private void checkTap(float px, float py) {
        if (!pendingTap) return;
        float dx = px - startX, dy = py - startY;
        if (dx * dx + dy * dy <= slopSquared) return;
        pendingTap = false;
        if (relative) return;
        view.removeCallbacks(longPress);
        syntheticButton = true;
        anchor(startX, startY);
        updateButtons();
    }

    private void moveContact(MotionEvent event) {
        // A finger can move out and back within a batch. Only send the final position.
        if (pendingTap) {
            int count = event.getHistorySize();
            for (int i = 0; i < count && pendingTap; i++)
                checkTap(event.getHistoricalX(0, i), event.getHistoricalY(0, i));
        }
        float px = event.getX(), py = event.getY();
        checkTap(px, py);
        if (relative) {
            x = Math.max(0, Math.min(1, x + (px - previousX) / viewport.width()));
            y = Math.max(0, Math.min(1, y + (py - previousY) / viewport.height()));
            output.pointer(x, y);
        } else position(px, py);
        previousX = px; previousY = py;
    }

    private void cancelTouch() {
        syntheticButton = false;
        forget();
    }

    private void anchor(float px, float py) {
        x = viewport.contentX(px); y = viewport.contentY(py);
    }

    private void position(float px, float py) {
        anchor(px, py);
        output.pointer(x, y);
    }

    private static float centroid(MotionEvent event, boolean horizontal) {
        float sum = 0;
        int count = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (event.getActionMasked() == MotionEvent.ACTION_POINTER_UP && i == event.getActionIndex()) continue;
            sum += horizontal ? event.getX(i) : event.getY(i);
            count++;
        }
        return count == 0 ? 0 : sum / count;
    }

    private void scrollPixels(float horizontal, float vertical) {
        if (!Float.isFinite(horizontal) || !Float.isFinite(vertical)) return;
        // Android content offsets grow right/down; wheel axes grow right/up.
        float h = horizontal / horizontalFactor, v = -vertical / verticalFactor;
        if (h != 0 || v != 0) output.scroll(x, y, h, v);
    }

    // An edge already positions the pointer. Do not send standalone motion for it.
    private boolean updateButtons() {
        int next = physicalButtons | (syntheticButton ? MotionEvent.BUTTON_PRIMARY : 0);
        int changed = buttons ^ next;
        if (changed == 0 || output == null) return false;
        long dispatch = ++dispatchEpoch;
        for (var button : BUTTONS) {
            int bit = mask(button);
            if ((changed & bit) == 0) continue;
            buttons ^= bit;
            output.button(x, y, button, (next & bit) != 0);
            if (dispatchEpoch != dispatch) return true;
        }
        buttons = next;
        return true;
    }

    private static int mask(HostedSurfaceOutput.Button button) {
        return switch (button) {
            case PRIMARY -> MotionEvent.BUTTON_PRIMARY;
            case MIDDLE -> MotionEvent.BUTTON_TERTIARY;
            case SECONDARY -> MotionEvent.BUTTON_SECONDARY;
            case BACK -> MotionEvent.BUTTON_BACK;
            case FORWARD -> MotionEvent.BUTTON_FORWARD;
        };
    }

    private void observe(MotionEvent event, String route) {
        if (observedCount == observed.length) return;
        int deviceId = event.getDeviceId();
        long shape = Integer.toUnsignedLong(event.getSource())
                | (long) event.getActionMasked() << 32 | (long) event.getToolType(0) << 40
                | (long) event.getPointerCount() << 44 | (long) event.getClassification() << 50
                | (long) event.getButtonState() << 54;
        for (int i = 0; i < observedCount; i++)
            if (observed[i] == shape && observedDevices[i] == deviceId) return;
        observed[observedCount] = shape;
        observedDevices[observedCount++] = deviceId;
        DesktopAutomationEventJournal.record("hosted_input", "pointer_route", true,
                "route=" + route + " source=0x" + Integer.toHexString(event.getSource())
                        + " device=" + deviceId + " action=" + event.getActionMasked()
                        + " tool=" + event.getToolType(0) + " pointers=" + event.getPointerCount()
                        + " classification=" + event.getClassification() + " buttons=" + event.getButtonState()
                        + " wheel=" + event.getAxisValue(MotionEvent.AXIS_HSCROLL) + "," + event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                        + " scrollPixels=" + event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE)
                        + "," + event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE));
    }
}
