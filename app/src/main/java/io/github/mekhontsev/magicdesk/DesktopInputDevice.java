package io.github.mekhontsev.magicdesk;

abstract class DesktopInputDevice {
    final String path;
    final String location;
    final int vendorId;
    final int productId;

    DesktopInputDevice(
            final String path,
            final String location,
            final int vendorId,
            final int productId) {
        this.path = path;
        this.location = location;
        this.vendorId = vendorId;
        this.productId = productId;
    }
}

final class DesktopMouseDevice extends DesktopInputDevice {
    // Matches the uinput identity in native/magicdesk_uinput_bridge.c, not a display name.
    static final String MAGICDESK_PORT = "magicdesk-mouse";
    static boolean isMagicDesk(int vendor, int product) {
        return vendor == 0x4d44 && product == 0x0001;
    }

    DesktopMouseDevice(
            final String path,
            final String location,
            final int vendorId,
            final int productId) {
        super(path, location, vendorId, productId);
    }
}

final class DesktopKeyboardDevice extends DesktopInputDevice {
    DesktopKeyboardDevice(
            final String path,
            final String location,
            final int vendorId,
            final int productId) {
        super(path, location, vendorId, productId);
    }
}

final class DesktopTouchscreenDevice extends DesktopInputDevice {
    DesktopTouchscreenDevice(
            final String path,
            final String location,
            final int vendorId,
            final int productId) {
        super(path, location, vendorId, productId);
    }
}
