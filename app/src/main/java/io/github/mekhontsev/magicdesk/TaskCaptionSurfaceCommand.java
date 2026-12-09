package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reports whether SurfaceFlinger is composing a window caption: Android's caption of a task, or
 * the title bar and border windows of a window frame at given display bounds.
 */
public final class TaskCaptionSurfaceCommand {
    private static final String DUMPSYS = "/system/bin/dumpsys";
    private static final long DUMP_TIMEOUT_MILLIS = 3_000L;
    private static final int DUMP_LIMIT_BYTES = 2 * 1024 * 1024;
    private static final Pattern CAPTION = Pattern.compile("Caption of Task=(\\d+)#.*");
    private static final Pattern VISIBILITY = Pattern.compile(
            "^\\s*(visible|invisible) reason=.*$");
    private static final Pattern RESULT = Pattern.compile(
            "(?m)^caption-surface=(visible|hidden|absent) task=(\\d+)$");
    private static final Pattern LAYER = Pattern.compile(
            "^\\s*Layer \\[.*?] (.*)#\\d+$");
    /**
     * A layer's display bounds. SurfaceFlinger prints them as left, top, bottom, right; either
     * order of the last two matches.
     */
    private static final Pattern LAYER_BOUNDS = Pattern.compile(
            "^\\s*bounds=\\{(-?[0-9.]+),(-?[0-9.]+),(-?[0-9.]+),(-?[0-9.]+)\\}.*$");
    private static final Pattern FRAME_RESULT = Pattern.compile(
            "(?m)^frame-surface=(visible|hidden|absent)"
                    + " bounds=(-?\\d+),(-?\\d+),(-?\\d+),(-?\\d+)$");

    private TaskCaptionSurfaceCommand() {
    }

    static String createCommand(final int... taskIds) {
        if (taskIds == null || taskIds.length == 0) {
            throw new IllegalArgumentException("at least one task is required");
        }
        final StringBuilder arguments = new StringBuilder();
        for (final int taskId : taskIds) {
            if (taskId < 0) {
                throw new IllegalArgumentException("invalid task id");
            }
            arguments.append(' ').append(taskId);
        }
        return AppProcessCommand.run(
                TaskCaptionSurfaceCommand.class.getName(),
                arguments.substring(1));
    }

    /**
     * Creates the command that reports whether SurfaceFlinger composes a window frame's title bar
     * or border window at each of {@code windows}, in display coordinates.
     */
    static String createFrameCommand(final List<ShellBounds> windows) {
        if (windows == null || windows.isEmpty()) {
            throw new IllegalArgumentException("at least one frame window is required");
        }
        final StringBuilder arguments = new StringBuilder("frame");
        for (final ShellBounds window : windows) {
            if (window.isEmpty()) {
                throw new IllegalArgumentException("empty frame window");
            }
            arguments.append(' ').append(window.left()).append(' ').append(window.top())
                    .append(' ').append(window.right()).append(' ').append(window.bottom());
        }
        return AppProcessCommand.run(
                TaskCaptionSurfaceCommand.class.getName(), arguments.toString());
    }

    public static void main(final String[] args) {
        if (args.length == 0) {
            usage();
            return;
        }
        if ("frame".equals(args[0])) {
            inspectFrameAndPrint(args);
            return;
        }
        final int[] taskIds = new int[args.length];
        try {
            for (int index = 0; index < args.length; index++) {
                taskIds[index] = Integer.parseInt(args[index]);
                if (taskIds[index] < 0) {
                    throw new NumberFormatException("negative task id");
                }
            }
            final Map<Integer, State> states = inspect(dumpLayers(), taskIds);
            for (final int taskId : taskIds) {
                System.out.printf(Locale.US,
                        "caption-surface=%s task=%d%n",
                        states.get(Integer.valueOf(taskId)).label,
                        Integer.valueOf(taskId));
            }
        } catch (IOException | InterruptedException | IllegalArgumentException error) {
            if (error instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            System.err.println("caption surface inspection failed: "
                    + usefulMessage(error));
            System.exit(1);
        }
    }

    private static void inspectFrameAndPrint(final String[] args) {
        try {
            if (args.length < 5 || (args.length - 1) % 4 != 0) {
                throw new IllegalArgumentException("frame windows need four coordinates each");
            }
            final List<ShellBounds> windows = new ArrayList<>();
            for (int index = 1; index < args.length; index += 4) {
                windows.add(new ShellBounds(
                        Integer.parseInt(args[index]), Integer.parseInt(args[index + 1]),
                        Integer.parseInt(args[index + 2]), Integer.parseInt(args[index + 3])));
            }
            final Map<ShellBounds, State> states = inspectFrame(dumpLayers(), windows);
            for (final ShellBounds window : windows) {
                System.out.printf(Locale.US, "frame-surface=%s bounds=%d,%d,%d,%d%n",
                        states.get(window).label,
                        Integer.valueOf(window.left()), Integer.valueOf(window.top()),
                        Integer.valueOf(window.right()), Integer.valueOf(window.bottom()));
            }
        } catch (IOException | InterruptedException | IllegalArgumentException error) {
            if (error instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            System.err.println("frame surface inspection failed: " + usefulMessage(error));
            System.exit(1);
        }
    }

    private static String dumpLayers() throws IOException, InterruptedException {
        final Process process = new ProcessBuilder(
                DUMPSYS, "SurfaceFlinger", "--layers")
                .redirectErrorStream(true)
                .start();
        final BoundedProcessRunner.Result result =
                BoundedProcessRunner.run(
                        process,
                        DUMP_TIMEOUT_MILLIS,
                        DUMP_LIMIT_BYTES);
        if (result.exitCode != 0) {
            throw new IOException(
                    "SurfaceFlinger dump exited " + result.exitCode);
        }
        if (result.truncated) {
            throw new IOException("SurfaceFlinger dump was truncated");
        }
        return result.output;
    }

    /**
     * Whether SurfaceFlinger composes a window frame's title bar or border window at each of
     * {@code windows}: the buffer layer of such a window at exactly those display bounds.
     */
    static Map<ShellBounds, State> inspectFrame(
            final String dump,
            final List<ShellBounds> windows) {
        final Map<ShellBounds, State> states = new LinkedHashMap<>();
        for (final ShellBounds window : windows) {
            states.put(window, State.ABSENT);
        }
        boolean frameLayer = false;
        State visibility = null;
        for (final String line : (dump == null ? "" : dump).split("\\R")) {
            final Matcher layer = LAYER.matcher(line);
            if (layer.matches()) {
                frameLayer = isFrameWindowLayer(layer.group(1));
                visibility = null;
                continue;
            }
            if (!frameLayer) {
                continue;
            }
            final Matcher visible = VISIBILITY.matcher(line);
            if (visible.matches()) {
                visibility = "visible".equals(visible.group(1))
                        ? State.VISIBLE : State.HIDDEN;
                continue;
            }
            final Matcher bounds = LAYER_BOUNDS.matcher(line);
            if (visibility == null || !bounds.matches()) {
                continue;
            }
            final ShellBounds window = matchingWindow(states.keySet(), bounds);
            if (window != null && states.get(window) != State.VISIBLE) {
                states.put(window, visibility);
            }
            frameLayer = false;
        }
        return states;
    }

    static Map<ShellBounds, State> parseFrameResult(
            final String output,
            final List<ShellBounds> windows) throws IOException {
        final Map<ShellBounds, State> states = new LinkedHashMap<>();
        final Matcher matcher = FRAME_RESULT.matcher(output == null ? "" : output);
        while (matcher.find()) {
            states.put(new ShellBounds(
                            Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3)),
                            Integer.parseInt(matcher.group(4)), Integer.parseInt(matcher.group(5))),
                    State.fromLabel(matcher.group(1)));
        }
        for (final ShellBounds window : windows) {
            if (!states.containsKey(window)) {
                throw new IOException("frame surface result missing " + window);
            }
        }
        return states;
    }

    /** A buffer layer of a frame window: its title bar window or one of its borders. */
    private static boolean isFrameWindowLayer(final String name) {
        return WindowFrameActivity.isFrameComponentName(name)
                || WindowFrameEdges.WINDOW_TITLE.equals(name);
    }

    private static ShellBounds matchingWindow(
            final Iterable<ShellBounds> windows,
            final Matcher bounds) {
        final long left;
        final long top;
        final long third;
        final long fourth;
        try {
            left = Math.round(Double.parseDouble(bounds.group(1)));
            top = Math.round(Double.parseDouble(bounds.group(2)));
            third = Math.round(Double.parseDouble(bounds.group(3)));
            fourth = Math.round(Double.parseDouble(bounds.group(4)));
        } catch (NumberFormatException error) {
            return null;
        }
        for (final ShellBounds window : windows) {
            if (left == window.left() && top == window.top()
                    && (third == window.bottom() && fourth == window.right()
                            || third == window.right() && fourth == window.bottom())) {
                return window;
            }
        }
        return null;
    }

    static Map<Integer, State> parseResult(
            final String output,
            final int... taskIds) throws IOException {
        final Map<Integer, State> states = new LinkedHashMap<>();
        final Matcher matcher = RESULT.matcher(output == null ? "" : output);
        while (matcher.find()) {
            states.put(
                    Integer.valueOf(Integer.parseInt(matcher.group(2))),
                    State.fromLabel(matcher.group(1)));
        }
        for (final int taskId : taskIds) {
            if (!states.containsKey(Integer.valueOf(taskId))) {
                throw new IOException(
                        "caption surface result missing task " + taskId);
            }
        }
        return states;
    }

    static Map<Integer, State> inspect(
            final String dump,
            final int... taskIds) {
        final Map<Integer, State> states = new LinkedHashMap<>();
        for (final int taskId : taskIds) {
            states.put(Integer.valueOf(taskId), State.ABSENT);
        }
        Integer pendingTaskId = null;
        boolean composition = true; // Some dumps contain just the indented layer records.
        boolean inspected = false;
        final Matcher header = SurfaceLayerDump.HEADER.matcher("");
        final Matcher caption = CAPTION.matcher("");
        final Matcher visibility = VISIBILITY.matcher("");
        for (var lines = (dump == null ? "" : dump).lines().iterator(); lines.hasNext();) {
            final String line = lines.next();
            final boolean section = SurfaceLayerDump.isSectionBoundary(line);
            final boolean layer = header.reset(line).matches();
            if (pendingTaskId != null && (section || layer || SurfaceLayerDump.STACK.matcher(line).matches())) {
                throw new IllegalArgumentException(
                        "caption visibility missing for task " + pendingTaskId);
            }
            if (section) {
                composition = line.equals(SurfaceLayerDump.COMPOSITION);
                inspected |= composition;
                continue;
            }
            if (!composition) continue;
            if (layer) {
                inspected = true;
                if (caption.reset(header.group(2)).matches()) {
                    final int taskId = Integer.parseInt(caption.group(1));
                    if (states.containsKey(taskId)) pendingTaskId = taskId;
                }
                continue;
            }
            if (pendingTaskId == null) {
                continue;
            }
            if (!visibility.reset(line).matches()) {
                continue;
            }
            final State observed = "visible".equals(visibility.group(1))
                    ? State.VISIBLE : State.HIDDEN;
            final State previous = states.get(pendingTaskId);
            if (previous != State.VISIBLE) {
                states.put(pendingTaskId, observed);
            }
            pendingTaskId = null;
        }
        if (!inspected) throw new IllegalArgumentException("SurfaceFlinger composition is unavailable");
        if (pendingTaskId != null) {
            throw new IllegalArgumentException(
                    "caption visibility missing for task " + pendingTaskId);
        }
        return states;
    }

    enum State {
        VISIBLE("visible"),
        HIDDEN("hidden"),
        ABSENT("absent");

        final String label;

        State(final String label) {
            this.label = label;
        }

        static State fromLabel(final String label) {
            for (final State state : values()) {
                if (state.label.equals(label)) {
                    return state;
                }
            }
            throw new IllegalArgumentException("invalid caption surface state");
        }
    }

    private static void usage() {
        System.err.println(
                "usage: TaskCaptionSurfaceCommand <task-id> [task-id...]"
                        + " | frame <left> <top> <right> <bottom> [...]");
        System.exit(64);
    }

    private static String usefulMessage(final Throwable error) {
        final String message = error.getMessage();
        return message == null || message.isEmpty()
                ? error.getClass().getSimpleName() : message;
    }
}
