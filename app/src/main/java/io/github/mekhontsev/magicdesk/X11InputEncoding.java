package io.github.mekhontsev.magicdesk;

/** X11 pointer buttons and keyboard input normalization. */
final class X11InputEncoding {
    private X11InputEncoding() { }

    static int button(HostedSurfaceOutput.Button button) {
        return switch (button) {
            case PRIMARY -> 1;
            case MIDDLE -> 2;
            case SECONDARY -> 3;
            case BACK -> 8;
            case FORWARD -> 9;
        };
    }

    // The shared evdev adapter owns the upper bound and Android fallback.
    static int scanCode(int scan) { return Math.max(0, scan); }

}
