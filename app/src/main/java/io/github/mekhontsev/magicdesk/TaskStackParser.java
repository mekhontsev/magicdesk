package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class TaskStackParser {
    private static final Pattern ROOT_TASK_PATTERN =
            Pattern.compile("RootTask id=(\\d+).* displayId=(\\d+)");
    private static final Pattern WINDOWING_MODE_PATTERN =
            Pattern.compile("mWindowingMode=([^\\s}]+)");
    private static final Pattern ACTIVITY_TYPE_PATTERN =
            Pattern.compile("mActivityType=([^\\s}]+)");
    private static final Pattern TOP_ACTIVITY_PATTERN =
            Pattern.compile("topActivity=ComponentInfo\\{([^}]+)\\}");
    private static final Pattern BOUNDS_PATTERN = Pattern.compile(
            "bounds=\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]");

    private TaskStackParser() {
    }

    static List<Entry> parse(final String output) {
        final List<Entry> tasks = new ArrayList<>();
        int rootTaskId = -1;
        int displayId = -1;
        String windowingMode = null;
        String activityType = null;
        Bounds rootBounds = null;

        for (final String line : output.split("\\r?\\n")) {
            final Matcher rootMatcher = ROOT_TASK_PATTERN.matcher(line);
            if (rootMatcher.find()) {
                rootTaskId = parseInt(rootMatcher.group(1));
                displayId = parseInt(rootMatcher.group(2));
                windowingMode = null;
                activityType = null;
                rootBounds = parseBounds(line);
                continue;
            }
            if (rootTaskId < 0) {
                continue;
            }
            if (line.contains("configuration=")) {
                final Matcher modeMatcher =
                        WINDOWING_MODE_PATTERN.matcher(line);
                if (modeMatcher.find()) {
                    windowingMode = modeMatcher.group(1);
                }
                final Matcher typeMatcher =
                        ACTIVITY_TYPE_PATTERN.matcher(line);
                if (typeMatcher.find()) {
                    activityType = typeMatcher.group(1);
                }
                continue;
            }

            final String trimmed = line.trim();
            if (!trimmed.startsWith("taskId=")
                    || !trimmed.contains(" topActivity=ComponentInfo{")) {
                continue;
            }
            final int colon = trimmed.indexOf(':');
            if (colon < 0) {
                continue;
            }
            final int taskId = parseInt(
                    trimmed.substring("taskId=".length(), colon));
            final String component = readComponent(trimmed, colon + 1);
            if (taskId < 0 || component == null
                    || "unknown".equals(component)
                    || component.indexOf('/') <= 0) {
                continue;
            }
            final String packageName =
                    component.substring(0, component.indexOf('/'));
            if (!PackageNameValidator.isSafe(packageName)) {
                continue;
            }
            final Matcher topActivityMatcher =
                    TOP_ACTIVITY_PATTERN.matcher(trimmed);
            final String topActivityName = topActivityMatcher.find()
                    ? topActivityMatcher.group(1) : component;
            final Bounds taskBounds = parseBounds(trimmed);
            tasks.add(new Entry(
                    rootTaskId,
                    taskId,
                    displayId,
                    packageName,
                    component,
                    topActivityName,
                    windowingMode,
                    activityType,
                    taskBounds == null ? rootBounds : taskBounds,
                    trimmed.contains(" visible=true")));
        }
        return foldWindowFrames(tasks);
    }

    /**
     * Presents each window that MagicDesk frames as one entry, as {@link TaskRepository} does:
     * its application task with the bounds of the frame task in the same window root. Every
     * child line reports its root's top activity, so a frame task would otherwise pass for the
     * application it frames; it is no task of its own.
     */
    private static List<Entry> foldWindowFrames(final List<Entry> tasks) {
        final Map<Integer, Entry> frames = new HashMap<>();
        for (final Entry task : tasks) {
            if (task.isWindowFrame() && task.rootTaskId != task.taskId) {
                frames.put(Integer.valueOf(task.rootTaskId), task);
            }
        }
        final List<Entry> result = new ArrayList<>(tasks.size());
        for (final Entry task : tasks) {
            if (task.isWindowFrame()) {
                continue;
            }
            final Entry frame = task.rootTaskId != task.taskId
                    ? frames.get(Integer.valueOf(task.rootTaskId)) : null;
            result.add(frame == null ? task : task.framedBy(frame));
        }
        return result;
    }

    private static String readComponent(
            final String line,
            final int start) {
        int componentStart = start;
        while (componentStart < line.length()
                && Character.isWhitespace(line.charAt(componentStart))) {
            componentStart++;
        }
        int componentEnd = componentStart;
        while (componentEnd < line.length()
                && !Character.isWhitespace(line.charAt(componentEnd))) {
            componentEnd++;
        }
        return componentEnd > componentStart
                ? line.substring(componentStart, componentEnd)
                : null;
    }

    private static int parseInt(final String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException error) {
            return -1;
        }
    }

    private static Bounds parseBounds(final String value) {
        final Matcher matcher = BOUNDS_PATTERN.matcher(value);
        if (!matcher.find()) {
            return null;
        }
        final Bounds bounds = new Bounds(
                parseInt(matcher.group(1)),
                parseInt(matcher.group(2)),
                parseInt(matcher.group(3)),
                parseInt(matcher.group(4)));
        return bounds.isEmpty() ? null : bounds;
    }

    static final class Entry {
        final int rootTaskId;
        final int taskId;
        final int displayId;
        final String packageName;
        final String componentName;
        final String topActivityName;
        final String windowingMode;
        final String activityType;
        /** The window's bounds: the outer edges of a window that MagicDesk frames. */
        final Bounds bounds;
        /** The application task's own bounds, inside the frame of a framed window. */
        final Bounds contentBounds;
        /** The frame task of a window that MagicDesk frames, or -1. */
        final int frameTaskId;
        final boolean visible;

        Entry(
                final int rootTaskId,
                final int taskId,
                final int displayId,
                final String packageName,
                final String componentName,
                final String topActivityName,
                final String windowingMode,
                final String activityType,
                final Bounds bounds,
                final boolean visible) {
            this(rootTaskId, taskId, displayId, packageName, componentName,
                    topActivityName, windowingMode, activityType, bounds, bounds,
                    -1, visible);
        }

        private Entry(
                final int rootTaskId,
                final int taskId,
                final int displayId,
                final String packageName,
                final String componentName,
                final String topActivityName,
                final String windowingMode,
                final String activityType,
                final Bounds bounds,
                final Bounds contentBounds,
                final int frameTaskId,
                final boolean visible) {
            this.rootTaskId = rootTaskId;
            this.taskId = taskId;
            this.displayId = displayId;
            this.packageName = packageName;
            this.componentName = componentName;
            this.topActivityName = topActivityName;
            this.windowingMode = windowingMode;
            this.activityType = activityType;
            this.bounds = bounds == null ? Bounds.EMPTY : bounds;
            this.contentBounds = contentBounds == null ? Bounds.EMPTY : contentBounds;
            this.frameTaskId = frameTaskId;
            this.visible = visible;
        }

        boolean isHome() {
            return "home".equals(activityType);
        }

        /** A window that MagicDesk frames: the application task of a window root. */
        boolean isFramedWindow() {
            return frameTaskId >= 0;
        }

        /** The title bar and border of a framed window, or null; see {@link WindowFrameGeometry}. */
        WindowFrameGeometry frameGeometry() {
            if (!isFramedWindow() || bounds.isEmpty() || contentBounds.isEmpty()) {
                return null;
            }
            return WindowFrameGeometry.between(
                    new ShellBounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
                    new ShellBounds(contentBounds.left, contentBounds.top,
                            contentBounds.right, contentBounds.bottom));
        }

        private boolean isWindowFrame() {
            return WindowFrameActivity.isFrameComponentName(componentName);
        }

        /** This application task as the window that {@code frame} frames. */
        private Entry framedBy(final Entry frame) {
            return new Entry(rootTaskId, taskId, displayId, packageName, componentName,
                    topActivityName, windowingMode, activityType, frame.bounds, bounds,
                    frame.taskId, visible);
        }
    }

    static final class Bounds {
        static final Bounds EMPTY = new Bounds(0, 0, 0, 0);

        final int left;
        final int top;
        final int right;
        final int bottom;

        Bounds(
                final int left,
                final int top,
                final int right,
                final int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        boolean isEmpty() {
            return left >= right || top >= bottom;
        }
    }
}
