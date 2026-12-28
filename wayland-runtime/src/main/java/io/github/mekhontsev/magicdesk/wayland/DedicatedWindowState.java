package io.github.mekhontsev.magicdesk.wayland;

import android.os.RemoteException;

/** A fitted, exclusive output can grant both states without resizing an Android task.
 * Requests may precede the output. A new output must answer the current revision again. */
final class DedicatedWindowState {
    private long fullscreen, maximize;

    void apply(WaylandSession.Window window, IWaylandServer server) throws RemoteException {
        if (window == null || !window.mapped()) return;
        if (window.requestSerial() != fullscreen) {
            fullscreen = window.requestSerial();
            server.confirmFullscreen(window.id(), fullscreen, window.fullscreen());
        }
        if (window.maximizeSerial() != maximize) {
            maximize = window.maximizeSerial();
            server.confirmMaximized(window.id(), maximize, window.maximized());
        }
    }
}
