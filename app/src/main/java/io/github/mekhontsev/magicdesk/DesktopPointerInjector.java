package io.github.mekhontsev.magicdesk;

import android.graphics.Point;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.MotionEvent;

/** Injects display-targeted pointer actions. */
public final class DesktopPointerInjector {
    private static final int WAIT_FOR_RESULT = 1;
    private static final int DRAG_STEPS = 8;

    private DesktopPointerInjector() { }

    public static void injectClickAt(int displayId, Point position, int button) {
        if (button != MotionEvent.BUTTON_PRIMARY && button != MotionEvent.BUTTON_SECONDARY)
            throw new IllegalArgumentException("unsupported pointer button: " + button);
        try {
            new Stream(displayId, true).press(position, null, button, 0);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("could not inject pointer click", error);
        }
    }

    static void injectMouseHover(int displayId, Point position) throws ReflectiveOperationException {
        new Stream(displayId, true).send(position.x, position.y, MotionEvent.ACTION_HOVER_MOVE, 0, 0);
    }

    static void injectSyntheticTouchLongPress(int displayId, Point position, long durationMillis)
            throws ReflectiveOperationException {
        if (durationMillis < 0) throw new IllegalArgumentException("negative press duration");
        new Stream(displayId, false).press(position, null, 0, durationMillis);
    }

    static void injectMouseDrag(int displayId, Point start, Point end, long durationMillis)
            throws ReflectiveOperationException {
        if (durationMillis < 0 || end == null) throw new IllegalArgumentException("invalid drag");
        new Stream(displayId, true).press(start, end, MotionEvent.BUTTON_PRIMARY, durationMillis);
    }

    /** A gesture keeps its device and downTime even across hotplug and lost Binder replies. */
    static final class Stream {
        final FrameworkInputInjectionApi api;
        final int display, device, source;
        final long downTime;
        final MotionEvent.PointerProperties[] properties = { new MotionEvent.PointerProperties() };
        final MotionEvent.PointerCoords[] coords = { new MotionEvent.PointerCoords() };

        Stream(int display, boolean mouse) throws ReflectiveOperationException {
            if (display < 0) throw new IllegalArgumentException("missing target display");
            this.display = display;
            api = FrameworkRuntime.current().inputInjection();
            source = mouse ? InputDevice.SOURCE_MOUSE : InputDevice.SOURCE_TOUCHSCREEN;
            // A physical touchscreen is routed to the phone, not to this synthetic touch's display.
            device = mouse ? mouseDeviceId() : KeyCharacterMap.VIRTUAL_KEYBOARD;
            properties[0].id = 0;
            properties[0].toolType = mouse ? MotionEvent.TOOL_TYPE_MOUSE : MotionEvent.TOOL_TYPE_FINGER;
            coords[0].size = 1;
            downTime = SystemClock.uptimeMillis();
        }

        void press(Point start, Point end, int button, long duration) throws ReflectiveOperationException {
            int x = start.x, y = start.y;
            try {
                down(x, y, button);
                if (end != null) {
                    for (int step = 1; step <= DRAG_STEPS; step++) {
                        // Keep the requested duration even when it isn't divisible by the step count.
                        long offset = duration / DRAG_STEPS * step + duration % DRAG_STEPS * step / DRAG_STEPS;
                        if (offset > 0) awaitOffset(offset);
                        x = (int) (start.x + ((long) end.x - start.x) * step / DRAG_STEPS);
                        y = (int) (start.y + ((long) end.y - start.y) * step / DRAG_STEPS);
                        send(x, y, MotionEvent.ACTION_MOVE, button, 0);
                    }
                } else if (duration > 0) {
                    awaitOffset(duration);
                }
            } catch (ReflectiveOperationException | RuntimeException | Error failure) {
                cancel(x, y, failure);
                throw failure;
            }
            up(x, y, button);
        }

        void down(int x, int y, int button) throws ReflectiveOperationException {
            send(x, y, MotionEvent.ACTION_DOWN, button, 0);
            if (button != 0) send(x, y, MotionEvent.ACTION_BUTTON_PRESS, button, button);
        }

        void cancel(int x, int y, Throwable failure) {
            try { send(x, y, MotionEvent.ACTION_CANCEL, 0, 0); }
            catch (ReflectiveOperationException | RuntimeException | Error cleanup) {
                ResourceCleanup.combine(failure, cleanup);
            }
        }

        void up(int x, int y, int button) throws ReflectiveOperationException {
            try {
                if (button != 0) send(x, y, MotionEvent.ACTION_BUTTON_RELEASE, 0, button);
            } catch (ReflectiveOperationException | RuntimeException | Error failure) {
                cancel(x, y, failure);
                throw failure;
            }
            send(x, y, MotionEvent.ACTION_UP, 0, 0);
        }

        private void awaitOffset(long offset) {
            long remaining = offset - (SystemClock.uptimeMillis() - downTime);
            if (remaining > 0) RuntimeDelays.pause(RuntimeDelays.Reason.INPUT_GESTURE, remaining);
        }

        void send(int x, int y, int action, int buttons, int changedButton) throws ReflectiveOperationException {
            coords[0].x = x;
            coords[0].y = y;
            coords[0].pressure = source == InputDevice.SOURCE_TOUCHSCREEN && action == MotionEvent.ACTION_DOWN ? 1 : 0;
            MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1,
                    properties, coords, 0, buttons, 1, 1, device, 0, source, 0);
            try {
                api.actionButton(event, changedButton);
                api.inject(display, event, WAIT_FOR_RESULT);
            } finally {
                event.recycle();
            }
        }
    }

    private static int mouseDeviceId() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(id);
            if (device != null && device.supportsSource(InputDevice.SOURCE_MOUSE)) return id;
        }
        return 0;
    }
}
