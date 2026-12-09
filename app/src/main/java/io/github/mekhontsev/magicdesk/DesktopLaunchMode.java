package io.github.mekhontsev.magicdesk;

enum DesktopLaunchMode {
    AUTO("auto"),
    WINDOWED("windowed"),
    FULLSCREEN("fullscreen");

    final String wireName;

    DesktopLaunchMode(final String wireName) {
        this.wireName = wireName;
    }

    static DesktopLaunchMode parse(final String value) {
        if (value != null) {
            for (final DesktopLaunchMode mode : values()) {
                if (mode.wireName.equalsIgnoreCase(value.trim())) {
                    return mode;
                }
            }
        }
        return AUTO;
    }

    static String semanticWindowingMode(final String nativeMode) {
        if ("freeform".equalsIgnoreCase(nativeMode)) {
            return WINDOWED.wireName;
        }
        if ("fullscreen".equalsIgnoreCase(nativeMode)) {
            return FULLSCREEN.wireName;
        }
        return nativeMode == null ? "" : nativeMode;
    }

    /** A task's mode as Desktop presents it: a captionless maximized window is windowed. */
    static String semanticWindowingMode(final TaskRepository.TaskEntry task) {
        return task.isCaptionlessWindow()
                ? WINDOWED.wireName : semanticWindowingMode(task.windowingMode);
    }

    static boolean matchesWindowingMode(
            final String requestedMode,
            final TaskRepository.TaskEntry task) {
        return requestedMode != null
                && (requestedMode.equalsIgnoreCase(task.windowingMode)
                        || requestedMode.equalsIgnoreCase(semanticWindowingMode(task)));
    }

    static boolean matchesWindowingMode(
            final String requestedMode,
            final String nativeMode) {
        return requestedMode != null
                && (requestedMode.equalsIgnoreCase(nativeMode)
                        || requestedMode.equalsIgnoreCase(
                                semanticWindowingMode(nativeMode)));
    }
}
