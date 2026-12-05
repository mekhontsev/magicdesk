package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;

import java.io.IOException;

final class FloatingWindowController {
    private FloatingWindowController() {
    }

    static Rect getDisplayBounds(final int displayId) throws IOException {
        final Rect visible = ApplicationDisplayCatalog.logicalBounds(MagicDeskApplication.applicationContext(), displayId);
        if (visible != null) return visible;
        if (!ShellAccess.isReady()) throw new IOException("display unavailable: " + displayId);
        final DesktopDisplayInfo display = DesktopDisplayCatalog.require(ShellAccess.listDesktopDisplays(), displayId, null);
        if (display.width <= 0 || display.height <= 0) throw new IOException("empty display bounds: " + displayId);
        return new Rect(0, 0, display.width, display.height);
    }

    static Rect getDefaultWindowBounds(final int displayId) throws IOException {
        final Rect display = getWorkAreaBounds(displayId);
        final int width = Math.min(1200,
                Math.max(Math.min(640, display.width()),
                        Math.round(display.width() * 0.625f)));
        final int height = Math.min(840,
                Math.max(Math.min(520, display.height()),
                        Math.round(display.height() * 0.72f)));
        final int left =
                display.left + (display.width() - width) / 2;
        final int top =
                display.top + (display.height() - height) / 2;
        return new Rect(left, top, left + width, top + height);
    }

    static Rect getWindowBounds(
            final int displayId,
            final RelativeWindowBounds preferred) throws IOException {
        if (preferred == null) {
            return getDefaultWindowBounds(displayId);
        }
        return preferred.resolve(getWorkAreaBounds(displayId));
    }

    static Rect getWorkAreaBounds(final int displayId) throws IOException {
        final Rect desktopWorkArea =
                DesktopRuntimeBridge.getDesktopWorkAreaBounds(displayId);
        return desktopWorkArea == null || desktopWorkArea.isEmpty()
                ? getDisplayBounds(displayId) : desktopWorkArea;
    }
}
