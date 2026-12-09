package io.github.mekhontsev.magicdesk;

import android.view.Display;

/** Defines behavior that must stay consistent across desktop displays. */
final class DesktopScreenPolicy {
    private DesktopScreenPolicy() {
    }

    static boolean isExternalDesktopSession(
            final int desktopDisplayId,
            final int activeDesktopDisplayId) {
        return isExternalDesktop(desktopDisplayId)
                && activeDesktopDisplayId == desktopDisplayId;
    }

    static boolean isExternalDesktop(final int desktopDisplayId) {
        return desktopDisplayId > Display.DEFAULT_DISPLAY;
    }

    /**
     * Turning the phone screen off would also hide a display viewer shown on it, often the only
     * view of this Desktop; turning it back on stays available whenever control is.
     */
    static boolean canTogglePhoneScreen(
            final boolean control,
            final boolean screenOff,
            final boolean phonePresentsViewer) {
        return control && (screenOff || !phonePresentsViewer);
    }

    static boolean canControlPhoneScreen(
            final boolean externalDesktopSession,
            final DesktopDisplayTarget target,
            final boolean shellReady,
            final boolean platformControlAvailable) {
        return shellReady
                && platformControlAvailable
                && externalDesktopSession
                && target != null
                && DesktopDisplayDrivers.forTarget(target)
                        .features().phoneScreenControl;
    }
}
