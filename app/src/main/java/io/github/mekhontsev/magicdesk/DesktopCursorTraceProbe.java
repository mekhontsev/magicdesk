package io.github.mekhontsev.magicdesk;

import java.io.IOException;

/**
 * Observes the resize cursor that a window's caption decides: WMShell's for Android's caption,
 * through its DESKTOP_MODE text ProtoLog when available, or a MagicDesk window frame's, through
 * the frame's debug trace.
 */
final class DesktopCursorTraceProbe implements AutoCloseable {
    static final int HORIZONTAL_RESIZE_POINTER_TYPE = 1014;

    private static final String PROTOLOG_GROUP = "WM_SHELL_DESKTOP_MODE";
    private static final String MARKER_TAG = "MagicDeskSelfTest";
    private static final String CURSOR_LOG_PREFIX =
            "DragResizeInputListener: update pointer icon from ";
    private static final String FRAME_TRACE_PROPERTY =
            "log.tag." + WindowFrameActivity.TAG;

    private final String mMarker;
    private final boolean mFrames;
    private boolean mEnabled;
    /** The frame trace level before this probe raised it; empty while unset. */
    private String mFrameTraceLevel = "";

    private DesktopCursorTraceProbe(final String marker, final boolean frames) {
        mMarker = marker;
        mFrames = frames;
    }

    /**
     * Starts tracing the cursor of window frames when {@code frames} is set, otherwise that of
     * Android's caption.
     */
    static DesktopCursorTraceProbe open(final boolean frames) throws IOException {
        final DesktopCursorTraceProbe probe = new DesktopCursorTraceProbe(
                "cursor-probe-" + Long.toHexString(System.nanoTime()), frames);
        if (frames) {
            probe.mFrameTraceLevel = ShellAccess.run(
                    "/system/bin/getprop " + FRAME_TRACE_PROPERTY).trim();
            probe.mEnabled = true;
            setFrameTraceLevel("DEBUG");
        } else {
            ShellAccess.run(
                    "/system/bin/cmd window shell protolog enable-text "
                            + PROTOLOG_GROUP);
            probe.mEnabled = true;
        }
        try {
            ShellAccess.run(
                    "/system/bin/log -t " + MARKER_TAG + " " + probe.mMarker);
            return probe;
        } catch (IOException error) {
            probe.close();
            throw error;
        }
    }

    String readPointerTransition() throws IOException {
        final String log = ShellAccess.run(
                "/system/bin/logcat -d -v brief -t 500");
        return findPointerTransition(log, mMarker);
    }

    @Override
    public void close() {
        if (!mEnabled) {
            return;
        }
        mEnabled = false;
        try {
            if (mFrames) {
                setFrameTraceLevel(mFrameTraceLevel);
            } else {
                ShellAccess.run(
                        "/system/bin/cmd window shell protolog disable-text "
                                + PROTOLOG_GROUP);
            }
        } catch (IOException ignored) {
            // The diagnostic must still clean up its desktop session.
        }
    }

    private static void setFrameTraceLevel(final String level) throws IOException {
        if (!level.isEmpty() && !level.matches("[A-Z]+")) {
            throw new IOException("invalid log level " + level);
        }
        ShellAccess.run("/system/bin/setprop " + FRAME_TRACE_PROPERTY + " "
                + (level.isEmpty() ? "''" : level));
    }

    /** The last cursor change that either trace reports after {@code marker}, or null. */
    static String findPointerTransition(
            final String log,
            final String marker) {
        if (log == null || marker == null) {
            return null;
        }
        final int markerIndex = log.lastIndexOf(marker);
        if (markerIndex < 0) {
            return null;
        }
        final String[] lines = log.substring(markerIndex).split("\\R");
        String lastTransition = null;
        for (final String line : lines) {
            for (final String prefix : new String[] {
                    CURSOR_LOG_PREFIX, WindowFrameActivity.POINTER_TRACE}) {
                final int transitionIndex = line.indexOf(prefix);
                if (transitionIndex >= 0) {
                    lastTransition = line.substring(transitionIndex).trim();
                }
            }
        }
        return lastTransition;
    }

    static boolean isPointerType(final String transition, final int type) {
        return transition != null && transition.endsWith(" to " + type);
    }
}
