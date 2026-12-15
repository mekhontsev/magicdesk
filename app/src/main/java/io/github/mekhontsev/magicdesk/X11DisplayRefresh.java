package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import io.github.mekhontsev.magicdesk.x11.X11Session;

/** Observes one elected display per X screen, never requests an Android display mode. */
final class X11DisplayRefresh implements DisplayManager.DisplayListener, AutoCloseable {
    private final DisplayManager displays;
    private X11Session screen;
    private int displayId = Display.INVALID_DISPLAY;
    private int published;
    private boolean primarySync;

    X11DisplayRefresh(Context context) { displays = context.getSystemService(DisplayManager.class); }

    synchronized void observe(X11Session next, int id) {
        if (screen == next && displayId == id) return;
        if (displayId < 0 && id >= 0) displays.registerDisplayListener(this, new Handler(Looper.getMainLooper()));
        else if (displayId >= 0 && id < 0) displays.unregisterDisplayListener(this);
        if (screen != next) published = 0;
        screen = next;
        displayId = id;
        sample();
    }

    private void sample() {
        Display display = displayId < 0 ? null : displays.getDisplay(displayId);
        int hz = display == null ? 60 : Math.round(display.getRefreshRate());
        if (hz < 24 || hz > 240) hz = 60;
        boolean sync = displayId == Display.DEFAULT_DISPLAY && display != null && display.getState() == Display.STATE_ON;
        if (published != hz || primarySync != sync) {
            screen.setRefreshRate(hz, sync);
            published = hz;
            primarySync = sync;
        }
    }

    @Override public synchronized void onDisplayChanged(int id) { if (screen != null && id == displayId) sample(); }
    @Override public void onDisplayRemoved(int id) { onDisplayChanged(id); }
    @Override public void onDisplayAdded(int id) { onDisplayChanged(id); }
    @Override public synchronized void close() {
        if (displayId >= 0) displays.unregisterDisplayListener(this);
        screen = null;
        displayId = Display.INVALID_DISPLAY;
        published = 0;
    }
}
