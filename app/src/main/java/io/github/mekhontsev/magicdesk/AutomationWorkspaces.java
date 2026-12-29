package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

import org.json.JSONException;
import org.json.JSONObject;

/** MCP sees local frames on their workspace, not a second task on each private display. */
final class AutomationWorkspaces {
    static Set<Integer> ids() {
        var ids = new LinkedHashSet<>(DesktopRuntimeBridge.workspaceDisplayIds());
        for (var workspace : BuiltInWindowRegistry.composedWorkspaces()) ids.add(workspace.output.id);
        return ids;
    }

    static int single() {
        return singleOr(null);
    }

    static int singleOr(Integer fallback) {
        var ids = ids();
        if (ids.isEmpty() && fallback != null) return fallback;
        if (ids.size() != 1) throw new IllegalStateException(ids.isEmpty()
                ? "No active desktop" : "Several desktops are running; specify displayId");
        return ids.iterator().next();
    }

    static ToolLaunchTarget placement(JSONObject args) {
        return ToolLaunchTarget.resolve(args.optString("placement", "auto"),
                args.has("displayId") ? AutomationJsonArguments.requiredInt(args, "displayId") : -1,
                DesktopEngine::has, AutomationWorkspaces::ids);
    }

    static ComposedWorkspace.Frame frame(int id) {
        for (var workspace : BuiltInWindowRegistry.composedWorkspaces()) {
            for (var frame : workspace.frames()) if (frame.task().taskId == id) return frame;
        }
        return null;
    }

    static java.util.Map<Integer, ComposedWorkspace.Frame> frames() {
        var frames = new java.util.LinkedHashMap<Integer, ComposedWorkspace.Frame>();
        for (var workspace : BuiltInWindowRegistry.composedWorkspaces())
            for (var frame : workspace.frames()) frames.put(frame.task().taskId, frame);
        return frames;
    }

    static TaskRepository.Snapshot project(TaskRepository.Snapshot raw,
            java.util.Map<Integer, ComposedWorkspace.Frame> frames) {
        if (raw == null || !raw.available || frames.isEmpty()) return raw;
        var tasks = new ArrayList<TaskRepository.TaskEntry>();
        for (var frame : frames.values()) tasks.add(frame.task());
        for (var task : raw.tasks) if (!frames.containsKey(task.taskId)) tasks.add(task);
        return new TaskRepository.Snapshot(tasks, raw.phoneTasks, true, "");
    }

    // Focus and geometry describe the frame. Android input windows and app
    // failures still belong to the private display, even when it is hidden.
    static TaskRepository.TaskEntry client(TaskRepository.TaskEntry task) {
        return client(task, task == null ? null : frame(task.taskId));
    }

    static TaskRepository.TaskEntry client(TaskRepository.TaskEntry task, ComposedWorkspace.Frame frame) {
        if (frame == null || task.displayId != frame.task().displayId) return task;
        return new TaskRepository.TaskEntry(task.rootTaskId, task.taskId, frame.sourceId(), task.packageName,
                task.componentName, task.topActivityName, task.windowingMode, task.bounds, task.activityType,
                task.densityDpi, task.home, task.visible, task.active, task.userId);
    }

    static JSONObject describe(JSONObject data, ComposedWorkspace.Frame frame) throws JSONException {
        if (frame == null) return data;
        return data.put("engine", "magicdesk").put("sourceDisplayId", frame.sourceId())
                .put("contentBounds", DesktopAutomationStateReader.rectJson(frame.content()))
                .put("minimized", !frame.task().visible)
                .put("arrangement", frame.arrangement() == null ? "windowed"
                        : frame.arrangement().name().toLowerCase(java.util.Locale.ROOT).replace("snap_", ""));
    }

    static DesktopAutomationResult act(ComposedWorkspace.Frame frame, java.util.function.Consumer<ComposedWindow> action) {
        return AutomationMainThread.await(AutomationMainThread.submit(() -> {
            var owner = frame.workspace();
            var host = BuiltInWindowRegistry.composed(owner.output.id, owner.output.uniqueId);
            var window = owner.find(frame.task());
            if (host != owner.host || window == null || window.projection.sourceId() != frame.sourceId())
                throw new IllegalStateException("Window no longer belongs to this desktop");
            action.accept(window);
            return new JSONObject().put("taskId", frame.task().taskId).put("displayId", owner.output.id)
                    .put("transitionPath", "magicdesk").put("accepted", true);
        }), "window action", false);
    }

    private AutomationWorkspaces() { }
}
