package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ExternalDisplayController {
    static final long START_TIMEOUT_MS = 10_000L;
    static final long STATE_POLL_MS = 100L;

    private static final String WM = "/system/bin/wm";
    private static final Pattern WM_SIZE_PATTERN =
            Pattern.compile("(?:Physical|Override) size: (\\d+)x(\\d+)");

    private ExternalDisplayController() {
    }

    public static int findExternalDisplayId() throws IOException {
        return findSource(ShellAccess.listDesktopDisplays(), "wired");
    }

    public static int findWiredDisplay(final String uniqueId) throws IOException {
        if (uniqueId == null || uniqueId.isEmpty()) throw new IOException("missing wired display identity");
        return findSource(ShellAccess.listDesktopDisplays(), "wired", uniqueId);
    }

    static int findWirelessDisplayId() throws IOException {
        return findSource(ShellAccess.listDesktopDisplays(), "wireless");
    }

    static int findOverlayDisplayId() throws IOException {
        return findSource(ShellAccess.listDesktopDisplays(), "overlay");
    }

    static int awaitOverlayDisplay() throws IOException {
        // DisplayManager may publish the overlay before WindowManager creates its DisplayContent.
        final long deadline = android.os.SystemClock.uptimeMillis() + START_TIMEOUT_MS;
        IOException pending = null;
        do {
            int id = findOverlayDisplayId();
            if (id > 0) {
                try {
                    if (ShellAccess.readDisplayDensity(id) > 0) return id;
                } catch (IOException notReady) {
                    pending = notReady;
                }
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.DISPLAY_STATE, STATE_POLL_MS);
        } while (android.os.SystemClock.uptimeMillis() < deadline);
        throw new IOException("Simulated display did not become ready in WindowManager", pending);
    }

    static int findSource(final DesktopDisplayInfo[] displays, final String source) {
        return findSource(displays, source, null);
    }

    private static int findSource(final DesktopDisplayInfo[] displays, final String source, final String uniqueId) {
        for (final DesktopDisplayInfo display : displays) {
            if (display.id > 0 && source.equals(display.source)
                    && (uniqueId == null || uniqueId.equals(display.uniqueId))) return display.id;
        }
        return -1;
    }

    static boolean displayExists(final int id) throws IOException {
        for (final DesktopDisplayInfo display : ShellAccess.listDesktopDisplays()) {
            if (display.id == id) return true;
        }
        return false;
    }

    static void ensureLandscape(final int displayId)
            throws IOException {
        final DisplaySize size = getDisplaySize(displayId);
        if (size.width < size.height) {
            ShellAccess.run(
                    WM + " size " + size.height + "x" + size.width
                            + " -d " + displayId);
        }
        ShellAccess.run(
                WM + " fixed-to-user-rotation -d " + displayId + " enabled");
        ShellAccess.run(
                WM + " user-rotation -d " + displayId + " lock 0");
    }

    static DisplaySize getDisplaySize(final int displayId) throws IOException {
        if (displayId < 0) {
            throw new IllegalArgumentException("invalid logical display id");
        }
        final String output = ShellAccess.run(
                WM + " size -d " + displayId);
        final Matcher matcher = WM_SIZE_PATTERN.matcher(output);
        int width = -1;
        int height = -1;
        while (matcher.find()) {
            width = Integer.parseInt(matcher.group(1));
            height = Integer.parseInt(matcher.group(2));
        }
        if (width <= 0 || height <= 0) {
            throw new IOException(
                    "could not read display size for " + displayId + ": "
                            + output.trim());
        }
        return new DisplaySize(width, height);
    }

    static final class DisplaySize {
        final int width;
        final int height;

        DisplaySize(final int width, final int height) {
            this.width = width;
            this.height = height;
        }
    }

}
