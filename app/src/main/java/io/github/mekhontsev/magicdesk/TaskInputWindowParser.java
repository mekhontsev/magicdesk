package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads task-related input state from {@code dumpsys input}. */
final class TaskInputWindowParser {
    private static final Pattern FRAME_PATTERN = Pattern.compile(
            "\\[(-?\\d+),\\s*(-?\\d+)]\\[(-?\\d+),\\s*(-?\\d+)]");
    private static final Pattern FOCUSED_DISPLAY_PATTERN = Pattern.compile(
            "(?m)^[ \\t]*FocusedDisplayId:[ \\t]*(-?\\d+)[ \\t]*$");
    private static final Pattern FOCUSED_APPLICATION_PATTERN = Pattern.compile(
            "(?m)^\\s*displayId=(\\d+), name='ActivityRecord\\{[^\\n]*\\st(\\d+)\\}'");
    private static final Pattern FOCUSED_WINDOW_NAME_PATTERN = Pattern.compile(
            "(?m)^[ \\t]*displayId=(\\d+), name='([^\\r\\n]+?)'(?:, [^\\r\\n]*)?[ \\t]*$");
    private static final Pattern WINDOW_TASK_PATTERN = Pattern.compile(
            "applicationInfo\\.name=ActivityRecord\\{[^\\n]*\\st(\\d+)(?:\\s|\\})");
    private static final Pattern WINDOW_COMPONENT_PATTERN = Pattern.compile(
            "applicationInfo\\.name=ActivityRecord\\{[^\\n]*?\\su\\d+\\s+"
                    + "([^\\s/]+)/[^\\s]+\\st(\\d+)(?:\\s|\\})");
    /** A line that starts a section of the dump: the dispatcher indents every line of its own. */
    private static final Pattern SECTION_START = Pattern.compile("(?m)^\\S");
    private static final String CRASH_DIALOG_PREFIX = "Application Error: ";
    private static final String ANR_DIALOG_PREFIX =
            "Application Not Responding: ";

    private TaskInputWindowParser() {
    }

    static Entry findCaption(final String dump, final int taskId) {
        return find(dump, "name=Embedded{Caption of Task=" + taskId + "},");
    }

    static Entry findResize(final String dump, final int taskId) {
        return find(dump,
                "name=Embedded{DragResizeInputListener of Surface(name="
                        + "Decor container of Task=" + taskId + ")/");
    }

    /**
     * The input windows of task {@code taskId}'s activities, in the dispatcher's order, topmost
     * first. Clones of mirrored displays are not among them.
     */
    static List<Entry> findTaskWindows(final String dump, final int taskId) {
        final List<Entry> windows = new ArrayList<>();
        if (dump == null || dump.isEmpty() || truncated(dump) || taskId < 0) {
            return windows;
        }
        for (final String rawLine : currentDispatcherState(dump).split("\\r?\\n")) {
            final Matcher task = WINDOW_TASK_PATTERN.matcher(rawLine);
            if (!task.find() || parseInteger(task.group(1), -1) != taskId) {
                continue;
            }
            final Entry entry = entry(rawLine);
            if (entry != null && !entry.hasConfig("CLONE")) {
                windows.add(entry);
            }
        }
        return windows;
    }

    static Entry findMaximizeMenu(final String dump, final int taskId) {
        final Entry direct = find(
                dump, "name=Maximize Menu for Task=" + taskId + ",");
        return direct != null ? direct : find(
                dump, "name=Embedded{Maximize Menu for Task=" + taskId + "},");
    }

    static boolean isTaskFocused(
            final String dump, final int displayId, final int taskId) {
        return readWindowSnapshot(dump).isTaskFocused(displayId, taskId);
    }

    static int findFocusedTaskId(final String dump, final int displayId) {
        return readWindowSnapshot(dump).focusedTaskId(displayId);
    }

    static int findFocusedDisplayId(final String dump) {
        return truncated(dump) ? -1 : focusedDisplay(currentDispatcherState(dump));
    }

    private static int focusedDisplay(final String dispatcher) {
        final Matcher matcher = FOCUSED_DISPLAY_PATTERN.matcher(dispatcher);
        return matcher.find() ? parseInteger(matcher.group(1), -1) : -1;
    }

    private static boolean truncated(final String dump) {
        return dump != null && dump.contains("[MagicDesk: command output truncated]");
    }

    /** Whether {@code dump} holds the input dispatcher's complete current state. */
    static boolean hasDispatcherState(final String dump) {
        return !truncated(dump) && !currentDispatcherState(dump).isEmpty();
    }

    static String describeFocus(final String dump, final int displayId) {
        return readWindowSnapshot(dump).describeFocus(displayId);
    }

    static WindowSnapshot readWindowSnapshot(final String dump) {
        final int length = dump == null ? 0 : dump.length();
        if (truncated(dump)) return WindowSnapshot.unavailable(length, true);
        final String dispatcher = currentDispatcherState(dump);
        if (dispatcher.isEmpty()) return WindowSnapshot.unavailable(length, false);

        final Map<Integer, Integer> applications = new LinkedHashMap<>();
        final Matcher apps = FOCUSED_APPLICATION_PATTERN.matcher(
                section(dispatcher, "FocusedApplications:", "FocusedWindows:"));
        while (apps.find()) {
            final int display = parseInteger(apps.group(1), -1);
            final int task = parseInteger(apps.group(2), -1);
            if (display >= 0 && task >= 0) applications.put(display, task);
        }
        final Map<String, WindowState> windows = new LinkedHashMap<>();
        final List<WindowState> taskWindows = new ArrayList<>();
        final List<WindowState> systemDialogs = new ArrayList<>();
        for (final String line : dispatcher.split("\\r?\\n")) {
            final WindowState window = parseWindowState(line);
            if (window == null) {
                continue;
            }
            final String key = windowKey(window.displayId, window.windowId);
            if (!window.isLive()) {
                // Remember an ineligible row without letting it replace the actual window.
                windows.putIfAbsent(key, window);
                continue;
            }
            windows.put(key, window);
            if (window.taskId >= 0) taskWindows.add(window);
            if (window.isErrorDialog()) {
                systemDialogs.add(window);
            }
        }

        final Map<Integer, FocusedWindow> focused = new LinkedHashMap<>();
        final String focusedWindows = section(
                dispatcher, "FocusedWindows:", "FocusRequests:");
        final Matcher matcher =
                FOCUSED_WINDOW_NAME_PATTERN.matcher(focusedWindows);
        while (matcher.find()) {
            final int displayId = parseInteger(matcher.group(1), -1);
            final Name name = splitWindowName(matcher.group(2));
            if (displayId < 0 || name.windowId.isEmpty()) {
                continue;
            }
            final WindowState mapped = windows.get(
                    windowKey(displayId, name.windowId));
            if (mapped != null && !mapped.isLive()) continue;
            final int applicationTaskId = applications.getOrDefault(displayId, -1);
            focused.put(Integer.valueOf(displayId), new FocusedWindow(
                    displayId,
                    name.windowId,
                    mapped == null ? name.title : mapped.title,
                    mapped == null ? -1 : mapped.taskId,
                    applicationTaskId,
                    mapped == null ? -1 : mapped.ownerPid,
                    mapped == null ? -1 : mapped.ownerUid,
                    mapped == null
                            ? packageFromTitle(name.title)
                            : mapped.packageName,
                    kindFor(mapped == null ? name.title : mapped.title,
                            mapped == null ? -1 : mapped.taskId,
                            mapped == null ? -1 : mapped.ownerUid)));
        }
        for (final FocusedWindow window : focused.values()) {
            if (window.isSystemDialog() && !containsWindow(
                    systemDialogs, window.displayId, window.windowId)) {
                systemDialogs.add(window);
            }
        }
        return new WindowSnapshot(focused, applications, taskWindows, systemDialogs,
                focusedDisplay(dispatcher), length, true, false);
    }

    static boolean hasVisibleNotificationPanel(
            final String dump, final int displayId) {
        if (truncated(dump)) return false;
        final String dispatcher = currentDispatcherState(dump);
        if (dispatcher.isEmpty()) {
            return false;
        }
        for (final String line : dispatcher.split("\\r?\\n")) {
            final WindowState window = parseWindowState(line);
            if (window == null
                    || window.displayId != displayId
                    || !window.isLive()) {
                continue;
            }
            final String title = window.title;
            if (title.contains("NotificationShade")
                    || title.contains("QuickSettings")) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsWindow(
            final List<WindowState> windows,
            final int displayId,
            final String windowId) {
        for (final WindowState window : windows) {
            if (window.displayId == displayId
                    && window.windowId.equals(windowId)) {
                return true;
            }
        }
        return false;
    }

    private static WindowState parseWindowState(final String line) {
        final int nameStart = line.indexOf("name=");
        final int nameEnd = line.indexOf(", id=", nameStart + 5);
        if (nameStart < 0 || nameEnd < 0 || !line.contains("displayId=")) {
            return null;
        }
        final Name name = splitWindowName(
                line.substring(nameStart + 5, nameEnd).trim());
        final Integer displayId = integerField(line, "displayId=", ",");
        if (displayId == null || name.windowId.isEmpty()) {
            return null;
        }
        final Matcher componentMatcher = WINDOW_COMPONENT_PATTERN.matcher(line);
        final int taskId;
        final String packageName;
        if (componentMatcher.find()) {
            packageName = componentMatcher.group(1);
            taskId = parseInteger(componentMatcher.group(2), -1);
        } else {
            final Matcher taskMatcher = WINDOW_TASK_PATTERN.matcher(line);
            taskId = taskMatcher.find()
                    ? parseInteger(taskMatcher.group(1), -1) : -1;
            packageName = packageFromTitle(name.title);
        }
        final int ownerPid = integerValue(line, "ownerPid=", ",");
        final int ownerUid = integerValue(line, "ownerUid=", ",");
        final String inputConfig = field(line, "inputConfig=", ", alpha=");
        return new WindowState(
                displayId.intValue(),
                name.windowId,
                name.title,
                taskId,
                ownerPid,
                ownerUid,
                packageName,
                kindFor(name.title, taskId, ownerUid),
                inputConfig.contains("NOT_VISIBLE"),
                inputConfig.contains("CLONE"));
    }

    private static int integerValue(
            final String line, final String prefix, final String suffix) {
        final Integer value = integerField(line, prefix, suffix);
        return value == null ? -1 : value.intValue();
    }

    private static int parseInteger(final String value, final int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException error) {
            return fallback;
        }
    }

    private static Name splitWindowName(final String value) {
        if (value == null) {
            return new Name("", "");
        }
        final String normalized = value.trim();
        final int separator = normalized.indexOf(' ');
        return separator < 0
                ? new Name(normalized, "")
                : new Name(
                        normalized.substring(0, separator),
                        normalized.substring(separator + 1).trim());
    }

    private static String packageFromTitle(final String title) {
        if (title == null) {
            return "";
        }
        final String normalized = title.trim();
        if (normalized.startsWith(CRASH_DIALOG_PREFIX)) {
            return normalized.substring(CRASH_DIALOG_PREFIX.length()).trim();
        }
        if (normalized.startsWith(ANR_DIALOG_PREFIX)) {
            return normalized.substring(ANR_DIALOG_PREFIX.length()).trim();
        }
        final int slash = normalized.indexOf('/');
        if (slash > 0) {
            return normalized.substring(0, slash);
        }
        return "";
    }

    private static String kindFor(
            final String title, final int taskId, final int ownerUid) {
        if (title != null && title.startsWith(CRASH_DIALOG_PREFIX)) {
            return WindowState.KIND_CRASH_DIALOG;
        }
        if (title != null && title.startsWith(ANR_DIALOG_PREFIX)) {
            return WindowState.KIND_ANR_DIALOG;
        }
        if (taskId >= 0) {
            return WindowState.KIND_APPLICATION;
        }
        return ownerUid == android.os.Process.SYSTEM_UID
                ? WindowState.KIND_SYSTEM_DIALOG
                : WindowState.KIND_UNKNOWN;
    }

    private static String windowKey(
            final int displayId, final String windowId) {
        return displayId + ":" + windowId;
    }

    /**
     * The input dispatcher's current state: its section of the dump, up to the next section, such
     * as the state it retained from its last ANR. Firmware may print the whole dump twice; the
     * first dispatcher state is the current one.
     */
    static String currentDispatcherState(final String dump) {
        if (dump == null || dump.isEmpty()) {
            return "";
        }
        final String marker = "Input Dispatcher State:";
        final int start = dump.indexOf(marker);
        if (start < 0) {
            return "";
        }
        final Matcher next = SECTION_START.matcher(dump);
        return next.find(start + marker.length())
                ? dump.substring(start, next.start()) : dump.substring(start);
    }

    private static String section(
            final String text, final String startMarker, final String endMarker) {
        final int start = text.indexOf(startMarker);
        if (start < 0) {
            return "";
        }
        final int contentStart = start + startMarker.length();
        final int end = text.indexOf(endMarker, contentStart);
        return end < 0
                ? text.substring(contentStart)
                : text.substring(contentStart, end);
    }

    private static Entry find(final String dump, final String marker) {
        if (dump == null || dump.isEmpty() || truncated(dump)) {
            return null;
        }
        for (final String rawLine : currentDispatcherState(dump).split("\\r?\\n")) {
            final int markerIndex = rawLine.indexOf(marker);
            if (markerIndex < 0) {
                continue;
            }
            final Entry entry = entry(rawLine);
            if (entry == null) {
                continue;
            }
            if (!entry.hasConfig("CLONE")) {
                return entry;
            }
        }
        return null;
    }

    private static Entry entry(final String line) {
        final Integer displayId = integerField(line, "displayId=", ",");
        final Frame frame = frameField(line);
        if (displayId == null || displayId < 0 || frame == null) {
            return null;
        }
        final int nameStart = line.indexOf("name=");
        final int nameEnd = nameStart < 0 ? -1 : line.indexOf(", id=", nameStart + 5);
        return new Entry(
                displayId.intValue(),
                nameEnd < 0 ? "" : splitWindowName(
                        line.substring(nameStart + 5, nameEnd)).title,
                frame,
                field(line, "inputConfig=", ", alpha="),
                field(line, "touchableRegion=", ", ownerPid="),
                field(line, ", token=", ", touchOcclusionMode="));
    }

    private static Frame frameField(final String line) {
        final String value = field(line, "frame=", ", globalScale=");
        if (value.isEmpty()) {
            return null;
        }
        final Matcher matcher = FRAME_PATTERN.matcher(value);
        if (!matcher.matches()) {
            return null;
        }
        try {
            return new Frame(
                    Integer.parseInt(matcher.group(1)),
                    Integer.parseInt(matcher.group(2)),
                    Integer.parseInt(matcher.group(3)),
                    Integer.parseInt(matcher.group(4)));
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static Integer integerField(
            final String line, final String prefix, final String suffix) {
        final String value = field(line, prefix, suffix);
        try {
            return value.isEmpty() ? null : Integer.valueOf(value);
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static String field(
            final String line, final String prefix, final String suffix) {
        final int start = line.indexOf(prefix);
        if (start < 0) {
            return "";
        }
        final int valueStart = start + prefix.length();
        final int end = line.indexOf(suffix, valueStart);
        if (end < valueStart) {
            return "";
        }
        return line.substring(valueStart, end).trim();
    }

    static final class Entry {
        final int displayId;
        /** The window's title: its name without the leading window id. */
        final String title;
        final Frame frame;
        final String inputConfig;
        final String touchableRegion;
        final String token;

        Entry(
                final int displayId,
                final String title,
                final Frame frame,
                final String inputConfig,
                final String touchableRegion,
                final String token) {
            this.displayId = displayId;
            this.title = title == null ? "" : title;
            this.frame = frame;
            this.inputConfig = inputConfig;
            this.touchableRegion = touchableRegion;
            this.token = token;
        }

        boolean hasConfig(final String name) {
            return inputConfig != null && inputConfig.contains(name);
        }

        boolean hasInputChannel() {
            return !hasConfig("NO_INPUT_CHANNEL")
                    && token != null
                    && !token.isEmpty()
                    && !"0x0".equals(token);
        }

        boolean hasTouchableRegion() {
            return touchableRegion != null
                    && !touchableRegion.isEmpty()
                    && !"<empty>".equals(touchableRegion);
        }
    }

    static final class WindowSnapshot {
        private final Map<Integer, FocusedWindow> mFocused;
        private final Map<Integer, Integer> mApplications;
        private final List<WindowState> mTaskWindows;
        private final List<WindowState> mSystemDialogs;
        final int focusedDisplayId;
        private final int mLength;
        final boolean available;
        private final boolean mTruncated;

        private WindowSnapshot(Map<Integer, FocusedWindow> focused, Map<Integer, Integer> applications,
                List<WindowState> taskWindows, List<WindowState> systemDialogs,
                int focusedDisplayId, int length, boolean available, boolean truncated) {
            mFocused = focused;
            mApplications = applications;
            mTaskWindows = taskWindows;
            mSystemDialogs = Collections.unmodifiableList(systemDialogs);
            this.focusedDisplayId = focusedDisplayId;
            mLength = length;
            this.available = available;
            mTruncated = truncated;
        }

        static WindowSnapshot unavailable() {
            return unavailable(0, false);
        }

        private static WindowSnapshot unavailable(int length, boolean truncated) {
            return new WindowSnapshot(Collections.emptyMap(), Collections.emptyMap(),
                    Collections.emptyList(), Collections.emptyList(), -1, length, false, truncated);
        }

        boolean isTaskFocused(int displayId, int taskId) {
            final FocusedWindow window = focusedWindow(displayId);
            return window != null && taskId >= 0 && !window.isSystemDialog()
                    && window.effectiveTaskId() == taskId;
        }

        int focusedTaskId(int displayId) {
            final FocusedWindow window = focusedWindow(displayId);
            return window == null || window.isSystemDialog() ? -1 : window.taskId;
        }

        String describeFocus(int displayId) {
            final String state = available ? "focusedDisplay=" + focusedDisplayId
                    + ", applicationTask=" + mApplications.getOrDefault(displayId, -1)
                    + ", windowTask=" + focusedTaskId(displayId)
                    + ", focusedWindow=" + (focusedWindow(displayId) != null)
                    : "dispatcher=unavailable";
            return state + ", chars=" + mLength + ", truncated=" + mTruncated;
        }

        List<FocusedWindow> focusedWindows() {
            return new ArrayList<>(mFocused.values());
        }

        FocusedWindow focusedWindow(final int displayId) {
            return mFocused.get(Integer.valueOf(displayId));
        }

        List<WindowState> systemDialogs() {
            return mSystemDialogs;
        }

        WindowState processWindow(
                final int displayId,
                final int taskId,
                final String processPackage) {
            if (processPackage == null || processPackage.isEmpty()) {
                return null;
            }
            for (final WindowState window : mTaskWindows) {
                if (window.displayId == displayId
                        && window.taskId == taskId && WindowState.KIND_APPLICATION.equals(window.kind)
                        && processPackage.equals(window.packageName)) {
                    return window;
                }
            }
            return null;
        }

        WindowState focusedDialogFor(
                final int displayId,
                final int taskId,
                final String packageName) {
            for (final FocusedWindow focused : mFocused.values()) {
                if (focused.displayId != displayId
                        || !focused.isSystemDialog()) {
                    continue;
                }
                if (focused.taskId == taskId
                        || (!focused.packageName.isEmpty()
                                && focused.packageName.equals(packageName))) {
                    return focused;
                }
            }
            return null;
        }

        WindowState errorDialogFor(
                final int displayId, final String packageName) {
            if (packageName == null || packageName.isEmpty()) {
                return null;
            }
            for (final WindowState dialog : mSystemDialogs) {
                if (dialog.displayId == displayId
                        && dialog.isErrorDialog()
                        && packageName.equals(dialog.packageName)) {
                    return dialog;
                }
            }
            return null;
        }

        boolean hasFocusedErrorDialogForApplication(final String packageName,
                final java.util.function.IntPredicate ownsUid) {
            for (final FocusedWindow dialog : mFocused.values()) {
                if (!dialog.isErrorDialog() || dialog.applicationTaskId < 0
                        || !dialog.packageName.equals(packageName)) continue;
                // Android owns the dialog. Its owner UID does not identify the failed app.
                final WindowState client = processWindow(dialog.displayId, dialog.applicationTaskId, packageName);
                if (client != null && client.ownerUid >= 0 && ownsUid.test(client.ownerUid)) return true;
            }
            return false;
        }
    }

    static class WindowState {
        static final String KIND_APPLICATION = "application";
        static final String KIND_CRASH_DIALOG = "crash_dialog";
        static final String KIND_ANR_DIALOG = "anr_dialog";
        static final String KIND_SYSTEM_DIALOG = "system_dialog";
        static final String KIND_UNKNOWN = "unknown";

        final int displayId;
        final String windowId;
        final String title;
        final int taskId;
        final int ownerPid;
        final int ownerUid;
        final String packageName;
        final String kind;
        final boolean notVisible;
        final boolean cloned;

        WindowState(
                final int displayId,
                final String windowId,
                final String title,
                final int taskId,
                final int ownerPid,
                final int ownerUid,
                final String packageName,
                final String kind,
                final boolean notVisible,
                final boolean cloned) {
            this.displayId = displayId;
            this.windowId = windowId == null ? "" : windowId;
            this.title = title == null ? "" : title;
            this.taskId = taskId;
            this.ownerPid = ownerPid;
            this.ownerUid = ownerUid;
            this.packageName = packageName == null ? "" : packageName;
            this.kind = kind == null ? KIND_UNKNOWN : kind;
            this.notVisible = notVisible;
            this.cloned = cloned;
        }

        boolean isLive() {
            return !notVisible && !cloned;
        }

        boolean isSystemDialog() {
            return KIND_CRASH_DIALOG.equals(kind)
                    || KIND_ANR_DIALOG.equals(kind)
                    || KIND_SYSTEM_DIALOG.equals(kind);
        }

        boolean isErrorDialog() {
            return KIND_CRASH_DIALOG.equals(kind)
                    || KIND_ANR_DIALOG.equals(kind);
        }
    }

    static final class FocusedWindow extends WindowState {
        final int applicationTaskId;

        FocusedWindow(
                final int displayId,
                final String windowId,
                final String title,
                final int taskId,
                final int applicationTaskId,
                final int ownerPid,
                final int ownerUid,
                final String packageName,
                final String kind) {
            super(displayId, windowId, title, taskId, ownerPid, ownerUid,
                    packageName, kind, false, false);
            this.applicationTaskId = applicationTaskId;
        }

        int effectiveTaskId() {
            return taskId >= 0 ? taskId : applicationTaskId;
        }
    }

    private static final class Name {
        final String windowId;
        final String title;

        Name(final String windowId, final String title) {
            this.windowId = windowId;
            this.title = title;
        }
    }

    static final class Frame {
        final int left;
        final int top;
        final int right;
        final int bottom;

        Frame(
                final int left,
                final int top,
                final int right,
                final int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        @Override
        public String toString() {
            return "[" + left + "," + top + "]["
                    + right + "," + bottom + "]";
        }
    }
}
