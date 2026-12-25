package io.github.mekhontsev.magicdesk;

import org.json.JSONArray;
import org.json.JSONObject;

/** Thin adapter to the same retained graphical sessions used by the manager. */
final class AutomationGraphics {
    static DesktopAutomationResult execute(String operation, JSONObject args, AutomationOperations operations) {
        if (operation.equals("graphics.inspect_window")) return AutomationGraphicsInspection.inspect(args);
        if (operation.equals("graphics.open_window")) {
            return AutomationToolWindows.open(args, false, (context, target, uniqueId, done) ->
                    AutomationMainThread.submit(() -> {
                        var session = requireSession(args);
                        long window = AutomationJsonArguments.requiredLong(args, "windowId");
                        if (window < 0 || (window == 0 && !session.desktop())
                                || (window != 0 && session.windows().stream().noneMatch(item -> item.id() == window)))
                            throw new IllegalArgumentException("Select a live window from graphics.list");
                        GraphicalSessions.openWindow(context, session, window, target, uniqueId, done);
                        return null;
                    }).whenComplete((unused, error) -> { if (error != null) done.onComplete(error); }));
        }
        return AutomationMainThread.await(AutomationMainThread.submit(() -> {
            var context = MagicDeskApplication.applicationContext();
            if (operation.equals("graphics.list")) {
                var workspaces = new JSONArray();
                for (var item : DesktopRuntimeBridge.getWorkspaces()) if (item.hasHost())
                    workspaces.put(new JSONObject().put("workspaceId", item.workspace().id)
                            .put("displayId", item.activeWorkspaceDisplayId()));
                return new JSONObject().put("sessions", snapshot()).put("workspaces", workspaces);
            } else if (operation.equals("graphics.start")) {
                String command = args.optString("command", "");
                if (!command.isBlank()) DesktopExecCommand.normalize(command);
                var offscreen = args.has("offscreen") ? size(args.getJSONObject("offscreen")) : null;
                var session = GraphicalSessions.start(context, GraphicalProtocol.parse(args.getString("protocol")),
                        args.getString("name"), command, args.optString("directory", ""),
                        DesktopExecBackend.parse(args.getString("backend")), args.optString("keyboardDirectory", ""),
                        args.optBoolean("wholeDesktop", false), GraphicalConnectionMode.parse(args.optString("connection", "auto")));
                if (offscreen != null) session.setOffscreen(offscreen);
                return describe(session).put("accepted", true);
            } else {
                var session = requireSession(args);
                switch (operation) {
                    case "graphics.inspect_session" -> {
                        var links = new JSONArray();
                        for (var link : LinuxConnections.androidWindows(session)) links.put(androidWindow(link, session.protocol()));
                        return describe(session).put("androidWindows", links)
                                .put("linuxSessions", LinuxAutomationLaunch.targets(session.id()));
                    }
                    case "graphics.set_workspace" -> GraphicalShells.select(session, args.getString("workspaceId"));
                    case "graphics.set_scale" -> GraphicalPresentationPreferences.save(context, session,
                            AutomationJsonArguments.requiredInt(args, "scalePercent"));
                    case "graphics.execute" -> {
                        String command = DesktopExecCommand.normalize(args.getString("command"));
                        var receipt = args.has("operationId")
                                ? operations.begin(operation, session.id(), args.getString("operationId"))
                                : operations.begin(operation, session.id());
                        try { session.execute(command, args.optString("directory", ""), receipt); }
                        catch (RuntimeException error) { receipt.complete(-1, "", error); throw error; }
                        return describe(session).put("accepted", true).put("operationId", receipt.id);
                    }
                    case "graphics.stop" -> session.close();
                    case "graphics.close_session" -> {
                        if (args.optBoolean("cancel", false)) session.cancelClose();
                        else session.requestClose();
                    }
                    case "graphics.set_offscreen" -> session.setOffscreen(args.getBoolean("enabled") ? size(args) : null);
                    case "graphics.close_window" -> {
                        long window = AutomationJsonArguments.requiredLong(args, "windowId");
                        if (window <= 0 || session.windows().stream().noneMatch(item -> item.id() == window))
                            throw new IllegalArgumentException("Select a live native client window");
                        session.closeWindow(window, args.optBoolean("force", false));
                    }
                    case "graphics.detach_viewer" -> session.detachViewer(AutomationJsonArguments.requiredInt(args, "taskId"));
                    default -> throw new IllegalArgumentException("Unknown graphical operation");
                }
                return describe(session).put("accepted", true);
            }
        }), operation, operation.equals("graphics.list") || operation.equals("graphics.inspect_session"));
    }

    static JSONObject androidWindow(AndroidWindow.Link link, GraphicalProtocol protocol) throws org.json.JSONException {
        var result = new JSONObject().put("taskId", link.taskId()).put("displayId", link.displayId())
                .put("package", link.packageName()).put("attached", link.attached()).put("focused", link.focused())
                .put("width", link.width()).put("height", link.height()).put("densityDpi", link.densityDpi());
        if (link.outputDisplayId() >= 0) result.put("outputDisplayId", link.outputDisplayId());
        if (link.reportedPid() > 0) result.put("reportedClient", new JSONObject().put("pid", link.reportedPid())
                .put(protocol == GraphicalProtocol.X11 ? "xid" : "xdgToplevelId", link.reportedWindow()));
        return result;
    }

    private static GraphicalSessions.Session requireSession(JSONObject args) throws org.json.JSONException {
        var session = GraphicalSessions.find(args.getString("sessionId"));
        if (session == null) throw new IllegalArgumentException("Graphical session is unavailable");
        return session;
    }

    static JSONArray snapshot() throws org.json.JSONException {
        return AutomationMainThread.read(() -> {
            JSONArray sessions = new JSONArray();
            for (var session : GraphicalSessions.list()) sessions.put(describe(session));
            return sessions;
        });
    }

    private static HostedOffscreen.Size size(JSONObject args) throws org.json.JSONException {
        return new HostedOffscreen.Size(AutomationJsonArguments.requiredInt(args, "width"),
                AutomationJsonArguments.requiredInt(args, "height"));
    }

    static JSONObject offscreen(GraphicalSessions.Session session) throws org.json.JSONException {
        var owner = session.offscreen();
        var outputs = new JSONArray();
        for (var output : owner.outputs()) outputs.put(new JSONObject().put("windowId", output.window)
                .put("width", output.image.width()).put("height", output.image.height())
                .put("ready", output.image.ready()).put("frameSequence", output.image.sequence())
                .put("error", output.image.failure()));
        return new JSONObject().put("enabled", owner.enabled()).put("error", owner.error())
                .put("outputs", outputs).put("coordinateSpace", "output_pixels");
    }

    static JSONObject describe(GraphicalSessions.Session session) throws org.json.JSONException {
        return describe(session, session.windows());
    }
    static JSONArray windows(GraphicalSessions.Session session, java.util.List<GraphicalSessions.Window> catalog) throws org.json.JSONException {
        JSONArray windows = new JSONArray();
        for (var window : catalog) {
            var item = window(window).put("protocolDetails", new JSONObject(session.windowDetails(window.id())));
            windows.put(item);
        }
        return windows;
    }
    static JSONObject describe(GraphicalSessions.Session session, java.util.List<GraphicalSessions.Window> catalog) throws org.json.JSONException {
        var shell = GraphicalShells.state(session.id());
        var identity = session.identity();
        var details = new JSONObject(session.details());
        return new JSONObject().put("sessionId", session.id()).put("name", session.name())
                .put("protocol", session.protocol().name().toLowerCase(java.util.Locale.ROOT))
                .put("state", session.state()).put("ready", session.ready()).put("error", session.error())
                .put("scalePercent", session.scalePercent()).put("scalePersistent", !session.presentationKey().isEmpty())
                .put("wholeDesktop", session.desktop()).put("windows", windows(session, catalog))
                .put("hosts", hosts(session))
                .put("closeRequested", session.shutdown().requested()).put("offscreen", offscreen(session))
                .put("executor", identity.backend().wireName).put("executorUid", identity.executorUid())
                .put("serverUid", identity.serverUid()).put("protocolDetails", details)
                .put("shellIntegration", new JSONObject().put("available", session.canIntegrateShell())
                        .put("workspaceId", shell.workspaceId()).put("displayId", shell.displayId()).put("error", shell.error()));
    }

    static JSONObject window(GraphicalSessions.Window window) throws org.json.JSONException {
        var layout = window.layout(); var limits = layout.constraints(); var control = window.control();
        var resize = limits.resize();
        return new JSONObject().put("windowId", window.id()).put("title", window.title()).put("mapped", window.mapped())
                .put("appId", window.appId()).put("role", window.role()).put("parentWindowId", layout.parent())
                .put("width", layout.width()).put("height", layout.height())
                .put("constraints", new JSONObject().put("minWidth", limits.minWidth()).put("minHeight", limits.minHeight())
                        .put("maxWidth", limits.maxWidth()).put("maxHeight", limits.maxHeight())
                        .put("resize", new JSONObject().put("baseWidth", resize.baseWidth()).put("baseHeight", resize.baseHeight())
                                .put("widthIncrement", resize.widthIncrement()).put("heightIncrement", resize.heightIncrement())
                                .put("minAspectX", resize.minAspectX()).put("minAspectY", resize.minAspectY())
                                .put("maxAspectX", resize.maxAspectX()).put("maxAspectY", resize.maxAspectY())
                                .put("aspectBaseWidth", resize.aspectBaseWidth()).put("aspectBaseHeight", resize.aspectBaseHeight())))
                .put("fullscreen", new JSONObject().put("serial", control.serial()).put("requested", control.requestedFullscreen())
                        .put("actual", nullable(control.actualFullscreen())))
                .put("maximization", new JSONObject().put("serial", control.maximizeSerial())
                        .put("requested", name(control.requestedMaximization())).put("actual", name(control.actualMaximization())))
                .put("interaction", new JSONObject().put("serial", control.interaction().serial())
                        .put("action", name(control.interaction().action())).put("attention", control.interaction().attention()));
    }

    static JSONArray hosts(GraphicalSessions.Session session) throws org.json.JSONException {
        var hosts = new JSONArray();
        for (var host : session.hosts()) {
            var workspace = DesktopRuntimeBridge.getWorkspaceRuntime(host.displayId());
            ShellTaskCatalog.Task task = null;
            boolean ownershipKnown = workspace == null || workspace.host() != null && workspace.host().shellTasks().available();
            if (workspace != null && ownershipKnown) for (var item : workspace.host().shellTasks().snapshot())
                if (item.task().taskId() == host.taskId()) { task = item.task(); break; }
            var item = new JSONObject().put("taskId", host.taskId()).put("displayId", host.displayId())
                    .put("windowId", host.windowId()).put("focused", host.focused()).put("attached", host.attached())
                    .put("wholeDesktop", host.wholeDesktop()).put("managed", ownershipKnown ? task != null : JSONObject.NULL)
                    .put("workspaceId", task == null ? JSONObject.NULL : workspace.id)
                    .put("state", task == null ? JSONObject.NULL : new JSONObject().put("fullscreen", task.fullscreen())
                            .put("maximized", task.maximized()).put("concealed", task.minimized()).put("active", task.active()));
            var geometry = host.geometry();
            item.put("content", geometry == null ? JSONObject.NULL : new JSONObject()
                    .put("coordinateSpace", "android_display_pixels").put("width", geometry.contentWidth()).put("height", geometry.contentHeight())
                    .put("bounds", new JSONObject().put("left", geometry.left()).put("top", geometry.top())
                            .put("right", geometry.right()).put("bottom", geometry.bottom())));
            hosts.put(item);
        }
        return hosts;
    }

    static Object nullable(Object value) { return value == null ? JSONObject.NULL : value; }
    static Object name(Enum<?> value) { return value == null ? JSONObject.NULL : value.name().toLowerCase(java.util.Locale.ROOT); }
    static java.util.Map<Integer, JSONObject> taskLinks() {
        return AutomationMainThread.read(() -> {
            var result = new java.util.LinkedHashMap<Integer, JSONObject>();
            for (var session : GraphicalSessions.list()) for (var host : session.hosts())
                result.put(host.taskId(), new JSONObject().put("sessionId", session.id()).put("protocol", name(session.protocol()))
                        .put("windowId", host.windowId()).put("wholeDesktop", host.wholeDesktop()));
            return result;
        });
    }

    private AutomationGraphics() { }
}
