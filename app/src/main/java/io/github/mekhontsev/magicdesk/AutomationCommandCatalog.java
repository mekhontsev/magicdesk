package io.github.mekhontsev.magicdesk;

import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Command schemas shared by the local CLI and the MCP adapter. */
final class AutomationCommandCatalog {
    private AutomationCommandCatalog() {
    }

    private static JSONObject guestExecutorProperties() throws JSONException {
        return new JSONObject().put("backend", enumProperty("Captured executor: app is MagicDesk's own UID; shell is the connected Android Shell/Root service. Default shell.", "app", "shell"));
    }

    static JSONArray create() throws JSONException {
        final JSONArray tools = definitions();
        for (int i = 0; i < tools.length(); ++i) withOutput(tools.getJSONObject(i));
        return tools;
    }

    static JSONObject describe(String name) throws JSONException {
        // Adapters may annotate or otherwise edit their copy, never the validation schema.
        return withOutput(new JSONObject(definition(name).toString()));
    }

    static JSONObject inputSchema(String name) throws JSONException {
        return new JSONObject(definition(name).getJSONObject("inputSchema").toString());
    }

    static void check(String name, JSONObject arguments) throws JSONException {
        AutomationCommandArguments.check(definition(name).getJSONObject("inputSchema"), arguments);
    }

    private static JSONObject withOutput(JSONObject tool) throws JSONException {
        return tool.put("outputSchema", resultSchema(tool.getString("name")));
    }

    private static JSONObject definition(String name) {
        final JSONObject tool = Index.tools.get(name);
        if (tool == null) throw new IllegalArgumentException("Unknown command: " + name);
        return tool;
    }

    private static final class Index {
        static final Map<String, JSONObject> tools = build();
        private static Map<String, JSONObject> build() {
            try {
                final JSONArray definitions = definitions();
                final var result = new HashMap<String, JSONObject>();
                for (int i = 0; i < definitions.length(); ++i) {
                    final JSONObject tool = definitions.getJSONObject(i);
                    final String name = tool.getString("name");
                    if (result.put(name, tool) != null) throw new IllegalStateException("Duplicate command: " + name);
                }
                return result;
            } catch (JSONException error) {
                throw new ExceptionInInitializerError(error);
            }
        }
    }

    static JSONArray definitions() throws JSONException {
        final JSONArray tools = new JSONArray()
                .put(readTool("guest.list", "List guest environments", "Read the selected executor's named environment catalog, as shroot does in that console. No Desktop or Termux requirement.",
                        objectSchema(guestExecutorProperties().put("library", stringProperty("Optional absolute library root.")))))
                .put(readTool("guest.inspect", "Inspect guest environment", "Read a named environment, immutable store identity, image configuration and backing dependencies.",
                        objectSchema(guestExecutorProperties().put("name", stringProperty("Environment name."))
                                .put("library", stringProperty("Optional absolute library root.")), "name")))
                .put(readTool("guest.launches", "List guest launches", "Read native owners of all launches in this environment, including CLI, terminal and graphical launches. Records survive app reconnect; no periodic process scan.",
                        objectSchema(guestExecutorProperties().put("name", stringProperty("Environment name."))
                                .put("library", stringProperty("Optional absolute library root.")), "name")))
                .put(destructiveTool("guest.stop", "Stop guest launch", "Request cancellation of one exact native launch tree. PID reuse cannot retarget it. Accepted is not completion; observe guest.launches until this ID disappears.",
                        objectSchema(guestExecutorProperties().put("name", stringProperty("Environment name."))
                                .put("launchId", stringProperty("Exact launchId returned by guest.launches."))
                                .put("library", stringProperty("Optional absolute library root.")), "name", "launchId")))
                .put(destructiveTool("guest.start", "Start guest operation", "Run the shared shroot CLI asynchronously as User (app) or the connected Shell service. Arguments begin with install, restore, backup, maintain, remove, prune, resolver, dns, exec or run. Returns an operationId, not completion. Observe guest.status. Does not require Termux or Desktop. Cancellation can leave published resources: inspect before retrying.",
                        objectSchema(guestExecutorProperties().put("arguments", arrayProperty("Literal CLI arguments; no shell parsing.", stringProperty("Argument.")))
                                .put("operationId", stringProperty("Optional unique ID, 16-64 letters, digits, underscores or hyphens. After disconnect query guest.status by this ID, never replay the start."))
                                .put("library", stringProperty("Optional absolute library root for this operation only.")), "arguments")))
                .put(readTool("guest.status", "Observe guest operation", "Read bounded output and exact completion, or event-wait after a revision. A timeout only ends observation. Results survive client disconnect, not app restart; up to 64 operations retained.",
                        objectSchema(new JSONObject().put("operationId", stringProperty("Exact accepted operation ID."))
                                .put("afterRevision", integerProperty("Wait for a greater revision; default -1 returns immediately."))
                                .put("timeoutMillis", integerRangeProperty("Observation bound in milliseconds, default 0.", 0, 30000)), "operationId")))
                .put(destructiveTool("guest.cancel", "Cancel guest operation", "Cancel only this operation's owned command tree. Observe completion; already committed files are not rolled back. Never infer safe replay from cancellation.",
                        objectSchema(new JSONObject().put("operationId", stringProperty("Exact accepted operation ID.")), "operationId")))
                .put(readTool("appearance.get", "Read shell appearance",
                        "Read effective and committed native shell configuration, workspace patch, known override keys, active preview ID, revision and process-wide active signalSources. Signal diagnostics do not start collection. Omit workspaceKey for global defaults. Independent of Desktop, shell access and Termux.", appearanceSchema(new JSONObject())))
                .put(readTool("appearance.schema", "Read shell configuration schema",
                        "Read the authoritative JSON Schema for native appearance, composition, symbols, feedback and motion. Does not change state.", emptySchema()))
                .put(readTool("appearance.themes", "Read built-in shell themes",
                        "Read complete bundled theme documents with ids and names. Pass a document to appearance.preview and confirm/cancel its exact previewId. Works without Desktop, shell or Termux; does not apply a theme.", emptySchema()))
                .put(readTool("appearance.validate", "Validate shell configuration",
                        "Validate and resolve a document without applying it. Reports JSON-pointer paths for invalid fields and component constraints.",
                        appearanceSchema(new JSONObject().put("document", openObjectProperty("Appearance document, or workspace patch resolved over global defaults. Discover fields with appearance.schema.")), "document")))
                .put(actionTool("appearance.preview", "Preview shell configuration",
                        "Apply a temporary, non-persisted configuration. Returns an exact previewId for confirm/cancel with the same workspaceKey. One preview per scope; process restart restores committed configuration.",
                        appearanceSchema(new JSONObject().put("document", openObjectProperty("Appearance document or sparse workspace patch; discover fields with appearance.schema.")), "document")))
                .put(actionTool("appearance.confirm", "Confirm shell preview",
                        "Persist the exact active preview. Stale preview IDs are rejected.",
                        appearanceSchema(new JSONObject().put("previewId", stringProperty("Exact active preview ID in the selected scope.")), "previewId")))
                .put(actionTool("appearance.cancel", "Cancel shell preview",
                        "Discard the exact preview and restore the committed configuration. Stale preview IDs cannot revert later changes.",
                        appearanceSchema(new JSONObject().put("previewId", stringProperty("Exact active preview ID in the selected scope.")), "previewId")))
                .put(actionTool("appearance.apply", "Apply shell appearance",
                        "Validate and replace the document or selected workspace patch, at most 32 KiB. Global omissions use built-in defaults; workspace omissions inherit global fields and arrays replace whole lists. Supersedes that scope's preview. Returns accepted values, not pixel-presentation or disk-completion acknowledgement.",
                        appearanceSchema(new JSONObject().put("document", openObjectProperty("Appearance document or sparse workspace patch. Workspace patches do not accept preset.")), "document")))
                .put(actionTool("appearance.preset", "Select appearance preset",
                        "Apply a built-in color, typography and shape preset while retaining panel geometry, resources and motion in the selected scope.",
                        appearanceSchema(new JSONObject().put("name", enumProperty("Built-in style.", "dark", "light", "contrast")), "name")))
                .put(actionTool("appearance.reset", "Reset shell appearance",
                        "Restore built-in global appearance, or remove the selected workspace override to resume global inheritance. Does not reset widgets or unrelated preferences.", appearanceSchema(new JSONObject())))
                .put(actionTool("appearance.import", "Preview appearance from file",
                        "Import JSON or a bounded theme ZIP from a verified ordinary shell-readable file and preview it in the selected scope. Also requires files_read. Returns an exact previewId; confirm explicitly with the same workspaceKey. A concurrent appearance change rejects the preview. Does not start Desktop.",
                        appearanceSchema(new JSONObject().put("path", stringProperty("Absolute shell-readable file path, for example returned by files.upload_commit."))
                                .put("format", enumProperty("File format; defaults to zip.", "json", "zip")), "path")))
                .put(actionTool("appearance.export", "Export appearance to file",
                        "Export a snapshot as JSON or a theme ZIP through the shared verified Files boundary. Creates a new file, choosing an available filename on collision; never overwrites an existing file. Returns the actual path for files.download_begin. Requires file service availability, not Desktop.",
                        appearanceSchema(new JSONObject().put("directory", stringProperty("Absolute existing shell-writable directory."))
                                .put("name", stringProperty("Requested filename; defaults to magicdesk-theme.zip or magicdesk-theme.json."))
                                .put("format", enumProperty("File format; defaults to zip.", "json", "zip")), "directory")))
                .put(destructiveTool("appearance.prune", "Remove unused theme bundles",
                        "Explicitly remove unused app-private theme bundles, retaining global and workspace current, committed, preview and staged resources. Does not remove external files or change the appearance. Cleanup prevents concurrent appearance publication.", emptySchema()))
                .put(readTool(
                        "get_state",
                        "Get desktop state",
                        "Read current MagicDesk runtime and desktop session state.",
                        emptySchema()))
                .put(readTool("graphics.inspect_window", "Inspect graphical window family",
                        "Read native X11/Wayland window structure, related dialogs, popups, surfaces and Android hosts. Not a widget tree. Bounds declare their coordinate space; Wayland ownerWindowId identifies each family's local origin. Does not open an output, focus or start Desktop. Mapping is not proof of unobscured pixels. Native and Android snapshots are not atomic. Missing window returns found=false; bounded traversal reports truncation.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Exact live graphical session id."))
                                .put("windowId", integerProperty("Selected native window id from graphics.list, not Android taskId."))
                                .put("limit", integerProperty("Maximum returned family windows, 1 through 256; default 256.")),
                                "sessionId", "windowId")))
                .put(readTool("graphics.list", "List graphical sessions",
                        "Read retained X11 and Wayland sessions and native window IDs. Does not create Android windows, claim input or start Desktop.", emptySchema()))
                .put(readTool("inspect_workspace", "Inspect workspace layout",
                        "Read the selected workspace's common shell model: native and Linux surfaces, layers, layout bounds, reservations, work area and managed tasks. Layout input bounds are not exact touch regions or proof of presented pixels. Does not start Desktop or create hosts.",
                        objectSchema(new JSONObject().put("workspaceId", stringProperty("Exact live workspace residency ID.")), "workspaceId")))
                .put(actionTool("set_task_state", "Set desktop task state",
                        "Set maximized, fullscreen or concealed state on either desktop through the same gateway as Linux panels. Maximize fills the work area. Concealment lowers a System task or minimizes a MagicDesk window. Returns acceptance; observe task_state. Never starts Desktop.",
                        objectSchema(new JSONObject().put("taskId", integerProperty("Android task ID on the desktop."))
                                .put("state", enumProperty("State to set.", "maximized", "fullscreen", "concealed"))
                                .put("enabled", booleanProperty("Explicit desired state, not a toggle.")), "taskId", "state", "enabled")))
                .put(destructiveTool("graphics.close_window", "Close graphical client",
                        "Send the native protocol close request, keeping any host for save/cancel confirmation. force disconnects that client and may close its other windows. Retained servers survive; application-owned sessions can end with their last window. Acceptance is not client destruction. Does not require an Android host or Desktop.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Live graphical session ID."))
                                .put("windowId", integerProperty("Native client window id, never zero."))
                                .put("force", booleanProperty("Disconnect the client instead of requesting close; default false.")), "sessionId", "windowId")))
                .put(actionTool("graphics.detach_viewer", "Detach desktop viewer",
                        "Close exactly one whole-desktop Android viewer while retaining its graphics session and clients. Rejects individual-client hosts; close those with close_task or graphics.close_window.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Live graphical session ID."))
                                .put("taskId", integerProperty("Whole-desktop viewer task from graphics.list hosts.")), "sessionId", "taskId")))
                .put(actionTool("graphics.set_workspace", "Select shell workspace",
                        "Explicitly bind a retained graphics session's shell components to an existing Desktop workspace. Use a live workspaceId from graphics.list, or an empty string to release. Closing the workspace revokes panels without stopping the graphics session. Does not start Desktop or acquire display input.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Live graphical session ID."))
                                .put("workspaceId", stringProperty("Exact workspace residency ID, or empty to release.")), "sessionId", "workspaceId")))
                .put(actionTool("graphics.start", "Start graphical session",
                        "Start a retained compositor through the selected executor, optionally running a startup command. Returns a sessionId before readiness; observe graphics.list. No Android window is opened. X11 and Wayland use a Vulkan/software compositor; Wayland accepts SHM and compatible linear DMA-BUF client buffers. Termux and root clients use a scoped named socket; UID-2000 shell clients receive one authorized connection FD. An expired observation does not cancel a dispatched start; inspect before retrying.",
                        objectSchema(new JSONObject().put("protocol", enumProperty("Display protocol.", "x11", "wayland"))
                                .put("backend", enumProperty("Explicit client executor; never elevated or replaced.", "app", "termux", "shell"))
                                .put("name", stringProperty("Session name, 1 to 128 characters."))
                                .put("command", stringProperty("Optional startup shell command."))
                                .put("directory", stringProperty("Optional absolute client working directory."))
                                .put("wholeDesktop", booleanProperty("For Wayland, the command launches a nested desktop compositor; closing its Android viewer retains the client. X11 always provides a whole-desktop viewer. Default false."))
                                .put("offscreen", offscreenSizeSchema())
                                .put("keyboardDirectory", stringProperty("Optional XKB host path or guest:/absolute/store. Defaults to built-in data for User/Shell and the Termux prefix for Termux."))
                                .put("connection", enumProperty("Default auto. inherited is Wayland-only. routed requires User/Shell and an explicit guest socket-route recipe; exports MAGICDESK_GRAPHICS_ENDPOINT for independent guest connections.", "auto", "inherited", "routed")),
                                "protocol", "backend", "name")))
                .put(readTool("graphics.inspect_session", "Inspect graphical session",
                        "Join Linux automation agents, native windows, Android viewers and Android apps hosted inside this session. Reported Linux IDs are client-local, never authority.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Exact ID from graphics.list.")), "sessionId")))
                .put(actionTool("graphics.execute", "Run graphical command",
                        "Run a command in a ready retained graphical session using its captured executor. Follow operationId with get_operation for the command result. No Desktop or Android placement changes.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Live graphical session ID."))
                                .put("operationId", stringProperty("Optional unique ID, 16-64 letters, digits, underscores or hyphens. After disconnect query get_operation by this ID, never replay the command."))
                                .put("command", stringProperty("Shell command."))
                                .put("directory", stringProperty("Optional absolute client working directory.")), "sessionId", "command")))
                .put(readTool("get_operation", "Read command result",
                        "Inspect or await a graphics.execute or background console.execute result. Timeout does not cancel. Keeps the latest 64 completed attempts in this runtime.",
                        objectSchema(new JSONObject().put("operationId", stringProperty("ID returned on acceptance."))
                                .put("timeoutMillis", integerRangeProperty("Wait for exit; default 0.", 0, 30000)), "operationId")))
                .put(actionTool("graphics.set_scale", "Set Linux interface scale",
                        "Set X11 or Wayland interface scale relative to the automatic Android host scale. 100 resets to automatic. Saves the launcher profile and updates its live sessions; ad-hoc sessions retain it only until stopped. Does not start Desktop. Client toolkits may defer updates until restart.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Live graphical session ID."))
                                .put("scalePercent", integerRangeProperty("Interface scale percentage.",
                                        AppPresentationProfile.MIN_SCALE_PERCENT, AppPresentationProfile.MAX_SCALE_PERCENT)),
                                "sessionId", "scalePercent")))
                .put(actionTool("graphics.stop", "Stop graphical session",
                        "Explicitly stop the retained server and disconnect its graphical clients. All its client hosts close; other graphical sessions are unaffected. This does not terminate arbitrary background jobs in the selected executor.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Live graphical session ID.")), "sessionId")))
                .put(actionTool("graphics.close_session", "Request graphical session closure",
                        "Ask existing native toplevels to close normally. Retains save/cancel dialogs and the server until all windows disappear; never escalates on a timer. Use graphics.stop for explicit force stop. cancel withdraws the pending server stop, not client close requests already delivered. Does not shut down the Linux OS or unrelated background jobs.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Live graphical session ID."))
                                .put("cancel", booleanProperty("Cancel pending server closure; default false.")), "sessionId")))
                .put(actionTool("graphics.set_offscreen", "Configure offscreen graphics",
                        "Enable a retained output without any Android window or virtual display. Detaches existing client hosts without closing clients; first release shell integration. width/height are required when enabling. An Android viewer later replaces offscreen presentation. Disabling releases outputs, not clients. Input/capture use graphicsSessionId and an output windowId from graphics.list. Wait for graphics_output_ready, not merely graphics_ready.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Live graphical session ID."))
                                .put("enabled", booleanProperty("Explicit desired state."))
                                .put("width", integerRangeProperty("Output pixel width; combined size at most 16 megapixels.", 1, 8192))
                                .put("height", integerRangeProperty("Output pixel height.", 1, 8192)), "sessionId", "enabled")))
                .put(actionTool("graphics.open_window", "Open graphical window",
                        "Borrow one native window in an ordinary MagicDesk Android host. windowId comes from graphics.list, not Android task IDs. Sessions advertising wholeDesktop accept 0 for their desktop viewer. Placement uses the shared tool launcher and does not claim input or start Desktop.",
                        objectSchema(toolPlacementProperties().put("sessionId", stringProperty("Live graphical session ID."))
                                .put("windowId", integerProperty("Native window ID, or 0 for a session advertising wholeDesktop.")), "sessionId", "windowId")))
                .put(readTool(
                        "get_pointer_state",
                        "Get pointer state",
                        "Read the active pointer relay, routing, and optional platform cursor position.",
                        objectSchema(new JSONObject().put(
                                "displayId", integerProperty(
                                        "Optional active desktop display id.")))))
                .put(readTool(
                        "list_displays",
                        "List displays",
                        "List connected displays, current modes and supported modes.",
                        emptySchema()))
                .put(readTool(
                        "list_tasks",
                        "List tasks",
                        "List tasks on all displays or one display. A MagicDesk window appears once on its desktop with its Android task ID, frame bounds and contentBounds in desktop pixels.",
                        objectSchema(new JSONObject()
                                .put("displayId", integerProperty(
                                        "Optional Android display id."))
                                .put("package", stringProperty(
                                        "Exact package filter."))
                                .put("mode", enumProperty(
                                        "Window mode filter.",
                                        "windowed", "freeform", "fullscreen"))
                                .put("query", stringProperty(
                                        "Package or component substring."))
                                .put("limit", integerProperty(
                                        "Page size from 1 to 200."))
                                .put("cursor", stringProperty(
                                        "Opaque cursor from the previous page.")))))
                .put(readTool(
                        "list_apps",
                        "List applications",
                        "List launchable Android application activities.",
                        objectSchema(new JSONObject()
                                .put("package", stringProperty(
                                        "Exact package filter."))
                                .put("query", stringProperty(
                                        "Label, package, or component substring."))
                                .put("limit", integerProperty(
                                        "Page size from 1 to 200."))
                                .put("cursor", stringProperty(
                                        "Opaque cursor from the previous page.")))))
                .put(readTool(
                        "get_app_presentation",
                        "Get application presentation",
                        "Read the saved interface scale and resolved task density for an Android application.",
                        objectSchema(new JSONObject().put(
                                "appIdentity", stringProperty(
                                        "Profile-scoped identity returned by list_apps.")),
                                "appIdentity")))
                .put(readTool(
                        "list_ui_elements",
                        "List desktop UI elements",
                        "List semantic controls from the live MagicDesk desktop UI with stable ids, state, actions, and display bounds.",
                        objectSchema(new JSONObject()
                                .put("displayId", integerProperty(
                                        "Optional active desktop display id."))
                                .put("query", stringProperty(
                                        "Optional id, role, label, or package substring."))
                                .put("includeHidden", booleanProperty(
                                        "Include registered controls that are currently hidden.")))))
                .put(readTool(
                        "get_events",
                        "Get automation events",
                        "Read the bounded structured automation event history.",
                        objectSchema(new JSONObject()
                                .put("afterId", integerProperty(
                                        "Return events newer than this id."))
                                .put("limit", integerProperty(
                                        "Maximum number of events, up to 256.")))))
                .put(readTool(
                        "get_diagnostics",
                        "Get diagnostics",
                        "Read one diagnostics section without building the full report. performance and transitions are independent one-shot system diagnostics.",
                        objectSchema(new JSONObject().put("section", enumProperty("Default full.", "full", "performance", "transitions",
                                "services", "displays", "input", "graphics", "capture", "events")))))
                .put(readTool(
                        "get_self_test",
                        "Get self-test result",
                        "Read current-run checks separately from the last saved result; each carries its run id.",
                        objectSchema(new JSONObject().put("includeReport",
                                booleanProperty("Include bounded text in the saved result; default false.")))))
                .put(actionTool(
                        "start_desktop",
                        "Start desktop",
                        "Start a desktop. Defaults to the live workspace engine, otherwise the control panel preference. Only system requires a portable workspace for untrusted public outputs. OUTCOME_UNKNOWN does not cancel startup; inspect workspaces and presentations.",
                        objectSchema(new JSONObject()
                                .put("engine", enumProperty("Window owner: system (Android 15+) or magicdesk (Android 11+).", "system", "magicdesk"))
                                .put("displayId", integerProperty("Exact display ID returned by list_displays."))
                                .put("uniqueId", stringProperty("Optional exact display identity."))
                                .put("portable", booleanProperty("Use a portable workspace even on a trusted output. Requires displayId; default false. Result id is the logical source, outputDisplayId is its presentation output."))
                                .put("target", enumProperty(
                                        "Target display environment.",
                                        "auto", "phone", "simulated",
                                        "wired", "wireless")))))
                .put(actionTool(
                        "create_display", "Create display",
                        "Create an owned display without starting a desktop or acquiring HOME. OUTCOME_UNKNOWN does not cancel creation; inspect list_displays before creating another display.",
                        objectSchema(new JSONObject()
                                .put("type", enumProperty("Display creation mechanism.", "virtual", "overlay"))
                                .put("sourceDisplayId", integerProperty("Optional creation reference, including 0; inherit its resolution, configured DPI and transitive origin. No task movement or presentation attachment."))
                                .put("sourceUniqueId", stringProperty("Expected reference identity; requires sourceDisplayId."))
                                .put("width", integerProperty("Width override in pixels; inherits the reference, otherwise 1920."))
                                .put("height", integerProperty("Height override in pixels; inherits the reference, otherwise 1080."))
                                .put("protectedContent", booleanProperty("Protected virtual source; default false. Requires secure-output permission in the current service and a secure Viewer output. Not available for overlay preview."))
                                .put("alwaysUnlocked", booleanProperty("Keep this virtual display outside the phone keyguard; default false, explicit opt-in only. Apps remain accessible through authorized automation/viewers while the phone is locked. Requires current-service permission; excludes overlay. Does not hold power or prevent process freezing; use device.keep_awake with displayId for bounded background work."))
                                .put("densityDpi", integerProperty("Density override; inherits the reference's saved DPI or current density, otherwise 160.")))))
                .put(actionTool("select_display_viewer", "Select viewer source",
                        "Change a viewer's source without moving applications. Output attachments exchange sources with another output attachment when needed; ordinary mirror windows never change other bindings or physical input. Waits for visible attachments; hidden viewers attach when shown. Omit sourceDisplayId for the previous source. OUTCOME_UNKNOWN does not cancel switching; re-list presentations before retrying a previous-source command.",
                        objectSchema(new JSONObject().put("viewerId", stringProperty("Live presentation ID."))
                                .put("sourceDisplayId", integerProperty("New source display; omitted means previous.")), "viewerId")))
                .put(actionTool(
                        "remove_display", "Remove display",
                        "Close any desktop on this display, then remove only the selected MagicDesk-owned display. Safe to repeat with the same displayId and uniqueId: retries join pending removal and absence succeeds. OUTCOME_UNKNOWN does not cancel removal. Observe display_absent for Android publication.",
                        objectSchema(new JSONObject()
                                .put("displayId", integerProperty("Owned display ID."))
                                .put("uniqueId", stringProperty("Exact identity returned by list_displays.")),
                                "displayId", "uniqueId")))
                .put(actionTool("control_display", "Control display",
                        "Route phone-attached mice and keyboards to a display without starting Desktop. Use -1 to restore prior routes. Waits for routing readiness; OUTCOME_UNKNOWN does not cancel selection.",
                        objectSchema(new JSONObject().put("displayId", integerProperty(
                                "Destination display ID, or -1 to release input.")), "displayId")))
                .put(actionTool("move_task", "Move task",
                        "Move a native task to a System desktop or independent display without routing input. For a MagicDesk window use launch_app on the desktop; close the frame before moving its task.",
                        objectSchema(new JSONObject().put("taskId", integerProperty("Existing task ID."))
                                .put("uniqueId", stringProperty("Optional exact destination display identity."))
                                .put("placement", enumProperty("Task owner; auto follows Desktop availability.", "auto", "desktop", "display"))
                                .put("mode", enumProperty("Window mode; independent freeform requires Shell and supporting firmware (not stock Nubia).", "auto", "windowed", "fullscreen"))
                                .put("displayId", integerProperty("Destination display ID.")), "taskId", "displayId")))
                .put(actionTool(
                        "close_desktop",
                        "Close desktop",
                        "Close the selected desktop without removing its display. System tasks become independent fullscreen. MagicDesk requests confirmation if windows are open; check confirmationRequired and wait for desktop_inactive.",
                        objectSchema(new JSONObject().put("displayId", integerProperty(
                                "Desktop display ID. Required when multiple workspaces are active.")))))
                .put(actionTool(
                        "launch_app",
                        "Launch application",
                        "Launch an Android application on an ordinary display or through the active Desktop. Ordinary launches return acceptance; use ui.wait to verify the interface.",
                        objectSchema(activityPlacementProperties()
                                        .put("appIdentity", stringProperty(
                                                "Profile-scoped identity returned by list_apps."))
                                        .put("component", stringProperty(
                                                "Optional flattened activity component."))
                                        .put("mode", enumProperty(
                                                "Launch mode.", "auto",
                                                "windowed", "fullscreen"))
                                        .put("instance", enumProperty(
                                                "Task instance policy.",
                                                "reuse", "new"))
                                        .put("preferredTaskId", integerProperty(
                                                "Existing task to activate when instance is reuse."))
                                        .put("bounds", relativeBoundsProperty(
                                                "Initial bounds within the work area, or display bounds without Desktop; requires windowed mode.")),
                                "appIdentity")))
                .put(actionTool(
                        "set_app_presentation",
                        "Set application presentation",
                        "Set an application interface scale and apply it to its live desktop tasks in one window transaction.",
                        objectSchema(new JSONObject()
                                        .put("appIdentity", stringProperty(
                                                "Profile-scoped identity returned by list_apps."))
                                        .put("scalePercent", integerRangeProperty(
                                                "Interface scale from 50 to 200 percent.",
                                                AppPresentationProfile
                                                        .MIN_SCALE_PERCENT,
                                                AppPresentationProfile
                                                        .MAX_SCALE_PERCENT)),
                                "appIdentity", "scalePercent")))
                .put(actionTool(
                        "reset_app_presentation",
                        "Reset application presentation",
                        "Restore Android's inherited display density for an application and its live desktop tasks.",
                        objectSchema(new JSONObject().put(
                                "appIdentity", stringProperty(
                                        "Profile-scoped identity returned by list_apps.")),
                                "appIdentity")))
                .put(actionTool(
                        "focus_task",
                        "Focus task",
                        "Activate a desktop task, restoring a minimized MagicDesk window if necessary. Observe task_focused to confirm focus.",
                        taskIdSchema()))
                .put(destructiveTool(
                        "close_task",
                        "Close task",
                        "Request closure without force-stopping the package. Graphical clients can ask to save or cancel. Wait for task_absent on the desktop display: a borrowed task may return to its original display.",
                        taskIdSchema()))
                .put(actionTool(
                        "set_window_mode",
                        "Set raw window mode",
                        "Directly change a task's native windowing mode without MagicDesk fullscreen-plane ownership. This diagnostic path can expose firmware behavior; use arrange_task maximize or restore for normal desktop behavior.",
                        objectSchema(new JSONObject()
                                        .put("taskId", integerProperty(
                                                "Android task id."))
                                        .put("mode", enumProperty(
                                                "Target window mode.",
                                                "windowed", "fullscreen"))
                                        .put("bounds", boundsProperty(
                                                "Optional bounds for windowed mode.")),
                                "taskId", "mode")))
                .put(actionTool(
                        "set_window_bounds",
                        "Set window bounds",
                        "Move and resize a native freeform task or MagicDesk window using outer bounds in desktop pixels.",
                        objectSchema(new JSONObject()
                                        .put("taskId", integerProperty(
                                                "Android task id."))
                                        .put("bounds", boundsProperty(
                                                "Required task bounds.")),
                                "taskId", "bounds")))
                .put(actionTool(
                        "show_start",
                        "Show Start",
                        "Open the MagicDesk Start menu on the selected desktop.",
                        objectSchema(new JSONObject().put("displayId", integerProperty(
                                "Desktop display ID. Required when multiple workspaces are active.")))))
                .put(actionTool(
                        "show_desktop",
                        "Toggle desktop",
                        "Toggle between the desktop and the current application workspace, waiting for the managed workspace command to complete.",
                        objectSchema(new JSONObject().put("displayId", integerProperty(
                                "Desktop display ID. Required when multiple workspaces are active.")))))
                .put(actionTool(
                        "invoke_ui_action",
                        "Invoke desktop UI action",
                        "Invoke an action through the live control's existing click or context-menu listener.",
                        objectSchema(new JSONObject()
                                        .put("displayId", integerProperty(
                                                "Optional active desktop display id."))
                                        .put("elementId", stringProperty(
                                                "Stable id returned by list_ui_elements."))
                                        .put("action", enumProperty(
                                                "Semantic action supported by the element.",
                                                "click",
                                                "secondary_click")),
                                "elementId", "action")))
                .put(actionTool(
                        "begin_trace",
                        "Begin operation trace",
                        "Mark the start of a bounded trace in MagicDesk's shared structured event journal.",
                        objectSchema(new JSONObject()
                                .put("displayId", integerProperty(
                                        "Optional display used to filter the final task snapshot."))
                                .put("label", stringProperty(
                                        "Optional caller label.")))))
                .put(actionTool(
                        "end_trace",
                        "End operation trace",
                        "Return events since begin_trace plus failures and final runtime and task snapshots.",
                        objectSchema(new JSONObject().put(
                                "traceId", stringProperty(
                                        "Trace id returned by begin_trace.")),
                                "traceId")))
                .put(actionTool(
                        "open_settings",
                        "Open settings",
                        "Open MagicDesk settings on the active desktop or phone.",
                        emptySchema()))
                .put(readTool(
                        "capture_screenshot",
                        "Capture screenshot",
                        "Capture a display or fresh task surface without focus changes. No Desktop required. Select displayId or taskId, not both. Hidden tasks may fail; secure content stays protected. Optional region uses source-image pixels before scaling. Compare frameHash at the same bounds and size using ifChangedSince.",
                        objectSchema(new JSONObject().put(
                                "displayId", integerProperty(
                                        "Display id; excludes taskId. With neither selector, defaults to active Desktop or display 0."))
                                .put("taskId", integerProperty("Capture only this task's surface, not its display. Excludes displayId."))
                                .put("maxWidth", integerRangeProperty("Downscale to fit; preserves aspect ratio.", 1, 8192))
                                .put("maxHeight", integerRangeProperty("Downscale to fit; preserves aspect ratio.", 1, 8192))
                                .put("metadataOnly", booleanProperty("Return frameHash and geometry only, without encoding a PNG."))
                                .put("ifChangedSince", stringProperty("Previous frameHash. Return an image only if different."))
                                .put("timeoutMillis", integerRangeProperty("Wait for a different frame; requires ifChangedSince. Default 0.", 0, 10000))
                                .put("region", objectSchema(new JSONObject()
                                        .put("left", integerProperty("Inclusive left source-image pixel."))
                                        .put("top", integerProperty("Inclusive top source-image pixel."))
                                        .put("right", integerProperty("Exclusive right source-image pixel."))
                                        .put("bottom", integerProperty("Exclusive bottom source-image pixel.")),
                                        "left", "top", "right", "bottom")))
                                .put("not", new JSONObject().put("required", new JSONArray()
                                        .put("displayId").put("taskId")))))
                .put(readTool(
                        "wait_for_state",
                        "Wait for state",
                        "Wait for an observable desktop, task, application health, system dialog, UI, or self-test condition. Native graphics_family conditions additionally require content permission.",
                        waitSchema()));
        tools.put(readTool(
                        "sample_pixels",
                        "Sample display pixels",
                        "Read up to 64 exact pixels from a display without creating a file or starting Desktop.",
                        pixelSampleSchema()))
                .put(actionTool(
                        "open_builtin",
                        "Open built-in window",
                        "Open a built-in application without starting Desktop or claiming input. Viewer options choose a source and mirror or output mode; output mode reuses the output's independent Viewer. An explicit source waits for Surface attachment, not the first rendered frame. OUTCOME_UNKNOWN does not cancel launch: inspect list_displays.presentations before retrying. Close an Activity Viewer with close_task; Stop showing releases an output without a task.",
                        objectSchema(toolPlacementProperties().put(
                                "builtin", enumProperty(
                                        "Built-in window.",
                                        "files", "console", "termux",
                                        "task_manager", "settings",
                                        "app_profiles",
                                        "diagnostics", "activity_explorer", "display_viewer", "composed_desktop", "graphics", "linux_install"))
                                .put("viewer", objectSchema(new JSONObject()
                                        .put("sourceDisplayId", integerProperty("Viewer source, including 0. Omit for interactive source selection."))
                                        .put("mode", enumProperty("Viewer only: mirror (default) opens a separate copy using normal placement; output reuses one independent fullscreen Viewer per output and connects owned virtual sources directly. Output requires sourceDisplayId and independent placement; use placement=display to avoid inheriting Desktop.", "mirror", "output"))
                                        .put("immersive", booleanProperty("Hide Viewer controls and system bars; requires sourceDisplayId. Defaults to true for output mode, false for mirror. Separate from managed/fullscreen task placement.")))),
                                "builtin")))
                .put(actionTool(
                        "arrange_task",
                        "Arrange task",
                        "Arrange the task on its owning desktop. System maximize and restore preserve fullscreen-plane ownership. MagicDesk maximize keeps the title bar; fullscreen hides it. Minimize requires a MagicDesk frame; focus_task brings it back.",
                        objectSchema(new JSONObject()
                                        .put("taskId", integerProperty(
                                                "Android task id."))
                                        .put("arrangement", enumProperty(
                                                "Target arrangement.",
                                                "left", "right",
                                                "top_left", "top_right",
                                                "bottom_left", "bottom_right",
                                                "minimize", "maximize", "fullscreen", "restore")),
                                "taskId", "arrangement")))
                .put(readTool(
                        "query_intent_handlers",
                        "Query Android handlers",
                        "Resolve visible Android activities, broadcast receivers, or services for a typed or raw Intent without executing it.",
                        intentSchema(true)))
                .put(actionTool(
                        "launch_intent",
                        "Launch Android Intent",
                        "Launch a typed or raw Activity Intent without requiring Desktop. Ordinary launches return acceptance; use ui.wait to verify the interface. An active Desktop destination retains managed placement.",
                        intentSchema(false)))
                .put(actionTool(
                        "open_uri",
                        "Open URI",
                        "Open a URI on an ordinary display or inside the active Desktop, preserving Android authorization.",
                        openUriSchema()))
                .put(actionTool(
                        "open_file",
                        "Open file",
                        "Grant and open one shell path or content URI through an Android Activity.",
                        openFileSchema()))
                .put(actionTool(
                        "share",
                        "Share content",
                        "Share text and shell files through Android with bounded temporary URI grants.",
                        shareSchema()))
                .put(readTool(
                        "list_android_actions",
                        "List Android actions",
                        "List stable semantic Android actions shared by MagicDesk UI, MCP, and App Functions.",
                        emptySchema()))
                .put(actionTool(
                        "invoke_android_action",
                        "Invoke Android action",
                        "Invoke a stable semantic Android action without requiring Desktop; an active Desktop destination retains managed placement.",
                        androidActionSchema()))
                .put(readTool(
                        "get_activity_history",
                        "Get Activity history",
                        "Read bounded compatibility evidence from Activity launches that already occurred.",
                        objectSchema(new JSONObject().put(
                                "limit", integerProperty(
                                        "Maximum launches, up to 64.")))))
                .put(readTool(
                        "list_app_actions",
                        "List application actions",
                        "List dynamic, pinned, cached, and manifest application shortcuts visible to MagicDesk.",
                        appTargetSchema(false)))
                .put(actionTool(
                        "invoke_app_action",
                        "Invoke application action",
                        "Launch a published application shortcut on an ordinary display or inside the active Desktop.",
                        appTargetSchema(true)))
                .put(readTool(
                        "list_notifications",
                        "List notifications",
                        "List active notifications and their opaque PendingIntent actions from the connected Android notification listener.",
                        objectSchema(new JSONObject().put(
                                "package", stringProperty(
                                        "Optional exact package filter.")))))
                .put(actionTool(
                        "invoke_notification",
                        "Invoke notification",
                        "Open, invoke an action on, or dismiss an active Android notification by its opaque key.",
                        notificationActionSchema()))
                .put(destructiveTool(
                        "get_intent_result",
                        "Get Activity result",
                        "Read an event-driven Activity result requested by launch_intent or open_file.",
                        objectSchema(new JSONObject()
                                .put("requestId", stringProperty(
                                        "Result request id returned by the launch tool."))
                                .put("waitMillis", integerProperty(
                                        "Optional event-driven wait, up to 60000 ms."))
                                .put("consume", booleanProperty(
                                        "Remove a terminal result and release its persisted URI grants after reading it.")),
                                "requestId")))
                .put(readTool(
                        "search_app_functions",
                        "Search App Functions",
                        "Discover Android App Functions through the shell-authorized framework service. Discovery requires API 37.",
                        appFunctionSearchSchema()))
                .put(actionTool(
                        "execute_app_function",
                        "Execute App Function",
                        "Execute an Android App Function through the shell-authorized framework service.",
                        appFunctionExecuteSchema()))
                .put(readTool(
                        "list_desktop_entries",
                        "List desktop applications",
                        "Discover .desktop applications from Desktop, Termux or installed guest environments. Does not require an active Desktop.",
                        objectSchema(new JSONObject()
                                .put("source", enumProperty("Catalog source; defaults to desktop.", "desktop", "termux", "guest"))
                                .put("query", stringProperty("Optional name or desktop-file path filter."))
                                .put("limit", integerProperty("Maximum entries, 1..256; defaults to 100.")))))
                .put(actionTool(
                        "launch_desktop_entry",
                        "Launch desktop entry",
                        "Launch a .desktop recipe through the same coordinator as Start. Termux and guest entries require exact catalog identities from list_desktop_entries. Does not require Desktop; acceptance is not application readiness.",
                        desktopEntrySchema()))
                .put(readTool(
                        "get_recording_status",
                        "Get recording status",
                        "Read the current desktop screen recording state.",
                        emptySchema()))
                .put(actionTool(
                        "start_recording",
                        "Start screen recording",
                        "Start recording the selected display with the configured audio mode.",
                        objectSchema(new JSONObject().put("displayId", integerProperty(
                                "Display ID. Required when multiple workspaces are active.")))))
                .put(actionTool(
                        "stop_recording",
                        "Stop screen recording",
                        "Finalize and save the active desktop recording.",
                        emptySchema()));
            tools.put(destructiveTool(
                        "force_stop_app",
                        "Force stop application",
                        "Force-stop an Android package by appIdentity or the application owning taskId. A hosted graphical task disconnects its guest client, including all windows sharing that client; a whole-X11-desktop task stops its session. No save confirmation. Exactly one selector is required.",
                        objectSchema(new JSONObject().put(
                                "appIdentity", stringProperty(
                                        "Profile-scoped Android identity returned by list_apps."))
                                .put("taskId", integerProperty("Task whose Android application or hosted client should be stopped.")))
                                .put("oneOf", eitherField("appIdentity", "taskId"))))
                .put(actionTool(
                        "send_broadcast",
                        "Send Android broadcast",
                        "Send a typed or raw broadcast Intent. Sensitive operation because it can trigger background state changes.",
                        intentSchema(true)))
                .put(actionTool(
                        "start_service",
                        "Start Android service",
                        "Start a typed or raw Android service Intent. Sensitive operation because it is an invisible background operation.",
                        intentSchema(true)))
                .put(readTool(
                        "clipboard.read_text",
                        "Read clipboard text",
                        "Read text from Android's system clipboard. Optional expectedText waits on clipboard-change events for an exact match; timeout returns matched=false, not copy completion. Requires content permission and may require a focused MagicDesk window.",
                        objectSchema(new JSONObject()
                                .put("expectedText", stringProperty("Optional exact text to await, at most 262144 characters."))
                                .put("timeoutMillis", integerProperty("Only with expectedText: 0 to 30000 ms; default 5000.")))))
                .put(actionTool(
                        "clipboard.write_text",
                        "Write clipboard text",
                        "Write bounded plain text to Android's system clipboard.",
                        objectSchema(new JSONObject()
                                        .put("text", stringProperty(
                                                "Text to place on the clipboard."))
                                        .put("label", stringProperty(
                                                "Optional clipboard label."))
                                        .put("sensitive", booleanProperty(
                                                "Mark clipboard previews as sensitive.")),
                                "text")))
                .put(actionTool(
                        "clipboard.open",
                        "Open clipboard link or file",
                        "Open the current clipboard file or web link through the shared Android launcher, without requiring Desktop.",
                        objectSchema(activityPlacementProperties())))
                .put(actionTool(
                        "clipboard.share",
                        "Share clipboard content",
                        "Open Android's share chooser for clipboard content without requiring Desktop.",
                        objectSchema(activityPlacementProperties())))
                .put(destructiveTool(
                        "clipboard.clear",
                        "Clear clipboard",
                        "Clear Android's system clipboard and a matching published MagicDesk file operation.",
                        emptySchema()))
                .put(actionTool(
                        "run_self_test",
                        "Run desktop self-test",
                        "Launch the built-in UI self-test on an exact display target.",
                        objectSchema(new JSONObject()
                                .put("engine", enumProperty("Window owner: system (default, Android 15+) or magicdesk (Android 11+).", "system", "magicdesk"))
                                .put("target", enumProperty(
                                        "Self-test display target.",
                                        "phone", "simulated",
                                        "wired", "wireless"))
                                .put("mode", enumProperty(
                                        "Execution mode. fail_fast stops after the first FAIL but still runs cleanup.",
                                        "full", "fail_fast")))))
                .put(actionTool(
                        "cancel_self_test",
                        "Cancel desktop self-test",
                        "Cancel one exact active self-test run and allow its cleanup to finish.",
                        objectSchema(new JSONObject().put(
                                "runId", integerProperty(
                                        "Exact run id returned by run_self_test.")),
                                "runId")))
                .put(actionTool(
                        "send_key",
                        "Send key",
                        "Send a key to the focused input window. For a fullscreen Viewer, address the source display.",
                        objectSchema(new JSONObject()
                                        .put("displayId", integerProperty(
                                                "Optional active display id."))
                                        .put("keyCode", stringProperty(
                                                "Android KEYCODE name.")),
                                "keyCode")))
                .put(actionTool(
                        "move_pointer",
                        "Move pointer",
                        "Inject mouse hover at absolute display coordinates. Does not reposition the hardware cursor. The next click_pointer uses these coordinates.",
                        objectSchema(new JSONObject()
                                        .put("displayId", integerProperty(
                                                "Optional active display id."))
                                        .put("x", integerProperty(
                                                "Horizontal display coordinate."))
                                        .put("y", integerProperty(
                                                "Vertical display coordinate.")),
                                "x", "y")))
                .put(actionTool(
                        "click_pointer",
                        "Click pointer",
                        "Click atomically at explicit x/y, otherwise consume the last move_pointer coordinates once, or use the current virtual mouse position. Explicit coordinates work without Desktop.",
                        objectSchema(new JSONObject()
                                .put("displayId", integerProperty(
                                        "Optional active display id."))
                                .put("button", enumProperty(
                                        "Pointer button.",
                                        "primary", "secondary"))
                                .put("x", integerProperty("Optional x; requires y."))
                                .put("y", integerProperty("Optional y; requires x.")))));
        addAndroidUiTools(tools);
        addInteractionTools(tools);
        addShellTools(tools);
        addTransferTools(tools);
        tools.put(destructiveTool("app.update", "Update MagicDesk",
                "Install a same-package, same-signer APK with no downgrade or data reset. Close Desktop and release input on any MagicDesk-owned display first. A one-operation privileged worker restores enabled MCP, bridges active phone keep-awake without extending its lease, and restores active black-screen mode through Control Panel. Reconnect and query app.update_status with the same updateId; wait for powerRestore to leave pending. Do not retry using a new id after a lost response.",
                objectSchema(new JSONObject().put("updateId", stringProperty("Unique client operation id, 16-64 letters, digits, underscores or hyphens."))
                        .put("path", stringProperty("Borrow an existing shell-readable APK without removing it. Exclusive with uploadId."))
                        .put("uploadId", stringProperty("Consume a fully transmitted, uncommitted upload. Requires files_write as well as update. The upload's destination is never published or removed."))
                        .put("sha256", stringProperty("Expected APK SHA-256 digest.")), "updateId", "sha256")
                        .put("oneOf", eitherField("path", "uploadId"))))
                .put(readTool("app.update_status", "MagicDesk update status", "Read the durable installer result. For installed receipts compare runningApp.apkSha256 to sha256 and runningApp.instanceId to previousInstanceId before relying on the current process.",
                        objectSchema(new JSONObject().put("updateId", stringProperty("Id passed to app.update.")), "updateId")));
        addOffscreenTargets(tools);
        return tools;
    }

    private static JSONObject offscreenSizeSchema() throws JSONException {
        return objectSchema(new JSONObject()
                .put("width", integerRangeProperty("Offscreen width in pixels; at most 16 megapixels total.", 1, 8192))
                .put("height", integerRangeProperty("Offscreen height in pixels. No Android display is created.", 1, 8192)), "width", "height");
    }

    private static void addOffscreenTargets(JSONArray tools) throws JSONException {
        var names = java.util.Set.of("capture_screenshot", "sample_pixels", "send_key", "move_pointer", "click_pointer",
                "input.gesture", "input.key_chord", "input.pointer_down");
        for (int i = 0; i < tools.length(); i++) {
            var tool = tools.getJSONObject(i);
            if (!names.contains(tool.getString("name"))) continue;
            tool.put("description", tool.getString("description")
                    + " Alternatively select graphicsSessionId for an offscreen Linux output, excluding Android selectors. Coordinates are output pixels; windowId is optional only with exactly one output. No Android input or privileged capture is used. Gestures become primary-pointer drags.");
            var schema = tool.getJSONObject("inputSchema");
            schema.getJSONObject("properties")
                    .put("graphicsSessionId", stringProperty("Retained offscreen graphics session, not a Linux AT-SPI session."))
                    .put("windowId", integerProperty("Offscreen output windowId from graphics.list; requires graphicsSessionId."));
            var required = schema.optJSONArray("required");
            if (required != null) {
                var kept = new JSONArray();
                for (int j = 0; j < required.length(); j++) if (!required.getString(j).equals("displayId")) kept.put(required.get(j));
                schema.put("required", kept);
            }
            schema.put("allOf", new JSONArray()
                    .put(new JSONObject().put("not", requiredOnly("graphicsSessionId", "displayId")))
                    .put(new JSONObject().put("not", requiredOnly("graphicsSessionId", "taskId")))
                    .put(new JSONObject().put("if", requiredOnly("windowId")).put("then", requiredOnly("graphicsSessionId"))));
            if (tool.getString("name").startsWith("input."))
                schema.put("oneOf", eitherField("displayId", "graphicsSessionId"));
        }
    }

    private static void addInteractionTools(final JSONArray tools) throws JSONException {
        final JSONObject item = objectSchema(new JSONObject()
                .put("id", stringProperty("Distinct result id, 1-80 characters."))
                .put("label", stringProperty("Visible label, 1-160 characters.")), "id", "label");
        final JSONObject action = objectSchema(new JSONObject(item.getJSONObject("properties").toString())
                .put("reply", booleanProperty("Collect an inline text reply; default false.")), "id", "label");
        tools.put(actionTool("dialog.show", "Ask the user",
                "Show an ordinary Android dialog on displayId (default 0), without starting Desktop. Returns a process-local requestId; use interaction.result to wait for the user's answer. Creation is not safe to replay after a lost response.",
                objectSchema(interactionProperties()
                        .put("displayId", integerProperty("Destination display, default 0. An active Desktop retains managed placement."))
                        .put("type", enumProperty("Dialog kind.", "text", "confirm", "choice"))
                        .put("initialText", stringProperty("Initial text, at most 8192 characters; text dialogs only."))
                        .put("choices", arrayProperty("1-32 choices; choice dialogs only.", item))
                        .put("multiple", booleanProperty("Allow several or no selected choices; default false.")), "title", "type")))
                .put(actionTool("notification.post", "Post a script notification",
                        "Post an Android notification without Desktop. Buttons return actionId, optionally text; they never execute code. Tapping the body returns actionId=open. The first action completes the request and removes the notification. Requires Android notification permission. Do not replay after a lost creation response.",
                        objectSchema(interactionProperties().put("actions", arrayProperty(
                                "Up to 3 buttons. IDs must be distinct; open is reserved for the body.", action)), "title")))
                .put(readTool("interaction.result", "Read a user response",
                        "Read or event-wait for a dialog or notification result. A wait timeout leaves state=pending and does not cancel the request. Results are non-consuming; not_found means expired retention or process restart, not a user answer.",
                        objectSchema(new JSONObject().put("requestId", stringProperty("Exact ID from creation."))
                                .put("waitMillis", integerProperty("Event wait from 0 to 30000 ms, default 0.")), "requestId")))
                .put(tool("interaction.close", "Close a user interaction",
                        "Cancel a pending dialog or notification and close its UI. Repeating close preserves an already completed result. Unknown IDs remain not_found.",
                        objectSchema(new JSONObject().put("requestId", stringProperty("Exact ID from creation.")), "requestId"),
                        false, false, true));
    }

    private static JSONObject interactionProperties() throws JSONException {
        return new JSONObject().put("title", stringProperty("Nonblank title, at most 160 characters."))
                .put("message", stringProperty("Optional message, at most 4096 characters."))
                .put("lifetimeMillis", integerProperty("Request lifetime, 1000-86400000 ms; default 3600000. Expiration closes UI independently of observation waits."));
    }

    private static void addAndroidUiTools(final JSONArray tools) throws JSONException {
        final JSONObject display = integerProperty("Exact Android display id from list_displays, including 0. No Desktop required.");
        final JSONObject selector = new JSONObject();
        for (final String key : java.util.List.of("package", "resourceId", "className", "text", "description", "name", "role", "accessibleId", "applicationId")) {
            selector.put(key, stringProperty("Exact full " + key + " match, up to 32768 UTF-16 units; all criteria must match the same node."));
        }
        for (final String key : java.util.List.of("enabled", "visible", "focused", "selected", "checked", "editable", "scrollable")) {
            selector.put(key, booleanProperty("Expected " + key + " state."));
        }
        addLinuxAutomationTools(tools);
        tools.put(readTool("ui.inspect", "Inspect UI",
                "Read accessibility nodes without activation. Select exactly one Android displayId/taskId or Linux sessionId from linux.list. Linux AT-SPI scopes optional applicationId to an exact unique bus owner; complete covers registered accessible applications, not every graphical window. Linux-only selectors: name, role, accessibleId, applicationId. Bounds are explicitly Linux screen pixels, not Android coordinates. Inaccessible/truncated trees never prove absence. Up to 4096 nodes, depth 40; Linux calls have a one-second reply timeout (three seconds for setup), not a total traversal deadline. Unrelated events do not extend call timeouts. Retained Linux text is bounded to 32768 codepoints per node and 256 Ki UTF-16 units per snapshot. Password values are redacted. Handles expire 60 seconds after publication or after four newer snapshots. Prefer semantic controls.",
                objectSchema(androidUiScopeProperties().put("selector", objectSchema(selector).put("minProperties", 1)))
                        .put("oneOf", new JSONArray().put(requiredOnly("displayId")).put(requiredOnly("taskId")).put(requiredOnly("sessionId")))))
                .put(readTool("ui.read_text", "Read UI text",
                        "Read text or description from one retained snapshot element without preview truncation. Pages use UTF-16 offsets in that same immutable revision; nextOffset=null ends it. No live refresh: inspect/wait again for current text. Password values and lengths stay redacted. Handles have the same expiry as ui.inspect.",
                        objectSchema(new JSONObject().put("elementId", stringProperty("Handle from ui.inspect/ui.wait."))
                                .put("field", enumProperty("Default text.", "text", "description"))
                                .put("offset", integerProperty("UTF-16 offset, default 0."))
                                .put("limit", integerProperty("Page length 1-32768 UTF-16 units, default 32768. Unicode-safe boundaries; limit=1 may return a two-unit character.")), "elementId")))
                .put(actionTool("ui.perform", "Act on UI element",
                        "Perform an advertised accessibility action on an elementId from ui.inspect/ui.wait. Refreshes window ownership and node identity; rejects moved/reassigned windows and expired handles, with no coordinate fallback. set_text preserves Unicode and line breaks. accepted is not proof of visual completion; verify using ui.wait.",
                        objectSchema(new JSONObject().put("elementId", stringProperty("Short-lived opaque node handle."))
                                .put("action", stringProperty("Exact action advertised by this node: Android actions, shared click/focus/set_text/select_text, or Linux atspi:NAME. No coordinate fallback."))
                                .put("text", stringProperty("Required for set_text, up to 32768 characters; empty clears the field."))
                                .put("start", integerProperty("Selection start for select_text."))
                                .put("end", integerProperty("Selection end for select_text.")), "elementId", "action")))
                .put(readTool("ui.wait", "Wait for UI",
                        "Event-driven exact selector match in one Android display/task or Linux session/application. Returns matched/timedOut, not a claimed action result. timeoutMillis bounds the entire wait, including Linux subscription setup and traversal; progress does not extend it. Missing/inaccessible targets, incomplete or redacted observations never prove absence. No periodic polling. ui.release cancels waits for the selected backend/session.",
                        objectSchema(androidUiScopeProperties()
                                .put("selector", objectSchema(selector).put("minProperties", 1))
                                .put("condition", enumProperty("Default present.", "present", "absent"))
                                .put("timeoutMillis", integerProperty("0-60000 ms, default 5000.")), "selector")
                                .put("oneOf", new JSONArray().put(requiredOnly("displayId")).put(requiredOnly("taskId")).put(requiredOnly("sessionId")))))
                .put(actionTool("ui.release", "Release UI observation",
                        "Release handles and cancel waits. With sessionId releases that Linux AT-SPI observation; otherwise releases Android UiAutomation. Does not close applications, the Linux session, or existing accessibility services.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Exact Linux session from linux.list; omit for Android.")))))
                .put(actionTool("input.pointer_down", "Hold mouse button",
                        "Press at x/y on a selected display; keep leaseId for input.pointer_move and input.pointer_up. One hold at a time; expires after 30 seconds idle. No Desktop required.",
                        objectSchema(pointerPosition().put("displayId", display)
                                .put("button", enumProperty("Default primary.", "primary", "secondary")), "x", "y")))
                .put(actionTool("input.pointer_move", "Move held pointer",
                        "Move the same pressed mouse to x/y and renew the hold. Use move_pointer for unpressed movement.",
                        objectSchema(pointerPosition().put("leaseId", stringProperty("Exact ID from input.pointer_down.")), "leaseId", "x", "y")))
                .put(actionTool("input.pointer_up", "Release held pointer",
                        "Release at the last position. cancel sends Android CANCEL; offscreen protocols only support releasing the button.",
                        objectSchema(new JSONObject().put("leaseId", stringProperty("Exact ID from input.pointer_down."))
                                .put("cancel", booleanProperty("Abort instead of committing on Android.")), "leaseId")))
                .put(actionTool("input.gesture", "Inject touch gesture",
                        "Inject a bounded touch gesture on an explicit display without Desktop. Uses screen pixels; prefer ui.perform when the app exposes an action. A drag holds first, then moves. Does not reposition the hardware mouse cursor.",
                        objectSchema(new JSONObject().put("displayId", display)
                                .put("type", enumProperty("Gesture type.", "tap", "long_press", "swipe", "drag"))
                                .put("points", arrayProperty("One point for tap/long_press; 2-32 ordered points for swipe/drag.",
                                        objectSchema(new JSONObject().put("x", integerProperty("Screen x, 0-32768."))
                                                .put("y", integerProperty("Screen y, 0-32768.")), "x", "y")))
                                .put("durationMillis", integerProperty("Movement/press duration 0-5000 ms; defaults tap=0, long_press=600, swipe/drag=400."))
                                .put("holdMillis", integerProperty("Drag's initial hold, 0-2000 ms, default 600.")), "displayId", "type", "points")))
                .put(actionTool("input.key_chord", "Inject key chord",
                        "Press 1-8 distinct Android key codes in order, then release in reverse order, including on failure. Example [CTRL_LEFT,A]. For a fullscreen Viewer address the source display. For Unicode text use ui.perform set_text.",
                        objectSchema(new JSONObject().put("displayId", display)
                                .put("keys", arrayProperty("Modifiers first, then the key; KEYCODE_ prefix is optional.", stringProperty("Android key name."))),
                                "displayId", "keys")))
                .put(actionTool("device.keep_awake", "Keep display awake temporarily",
                        "Keep a display active for 1 second to 30 minutes. Omitted/zero displayId retains an already awake, unlocked phone without privileged access. A nonzero displayId requires an owned virtual display and shell access; holds only that display's power and scoped application background protection. Does not unlock the phone or change keyguard policy. Returns a leaseId; renew the exact lease. Automatically releases on expiry, display removal or runtime exit.",
                        objectSchema(new JSONObject().put("displayId", integerProperty("Phone (0/default), or an owned virtual display for background work."))
                                .put("durationMillis", integerProperty("1000-1800000 ms, default 300000."))
                                .put("leaseId", stringProperty("Required only to renew the currently held lease.")))))
                .put(actionTool("device.release_awake", "Release awake lease",
                        "Release the exact awake lease; a stale leaseId cannot release a newer lease.",
                        objectSchema(new JSONObject().put("leaseId", stringProperty("Id returned by device.keep_awake.")), "leaseId")))
                .put(actionTool("device.set_black_screen", "Set phone black-screen mode",
                        "When enabled, bring Control Panel to the foreground on the phone and apply its black, touch-blocking, minimum-brightness keep-awake mode. Confirms the focused window applied the policy, not just launch acceptance. Requires an awake, unlocked phone; never unlocks it. A volume-button press and release exits and returns to the previous foreground app, unless entered from the panel or restored after an update. Disabling only removes the mode, without opening or foregrounding any window. Ordinary app APIs; no Shell or Desktop prerequisite. Mode ends when Control Panel leaves the foreground or the app restarts; this is not a lock screen.",
                        objectSchema(new JSONObject().put("enabled", booleanProperty("Explicit desired state, not a toggle.")), "enabled")));
    }

    private static JSONObject androidUiScopeProperties() throws JSONException {
        return new JSONObject().put("sessionId", stringProperty("Linux session identity from linux.list; excludes displayId/taskId/windowId."))
                .put("applicationId", stringProperty("Linux-only exact unique D-Bus owner from a node. Omit to inspect registered applications."))
                .put("displayId", integerProperty("Exact Android display id, including 0. Mutually exclusive with taskId/sessionId. No Desktop required."))
                .put("taskId", integerProperty("Exact Android task id. Mutually exclusive with displayId. Only accessibility windows owned by this task; no focus or display changes."))
                .put("windowId", integerProperty("Optional Android accessibility window id from ui.inspect. Excludes rootElementId."))
                .put("rootElementId", stringProperty("Optional retained handle: refresh and inspect only its subtree. Excludes windowId; must belong to the selected display/task. Reinspect after window movement."))
                .put("maxNodes", integerProperty("Maximum returned nodes/matches, 1-256, default 200. Traversal is separately bounded to 4096 nodes, depth 40, 3 seconds."));
    }

    private static void addLinuxAutomationTools(JSONArray tools) throws JSONException {
        JSONObject session = stringProperty("Exact connected Linux session from linux.list, not a graphics session id. Restart creates a new identity.");
        tools.put(readTool("linux.list", "List Linux sessions", "List connected Linux sessions with their captured graphics/executor identity. No bus activation or process scanning. Includes native Termux, PRoot and Shroot when launched through shared graphics services.", emptySchema()))
                .put(readTool("linux.inspect", "Inspect Linux session", "Read captured guest UID, agent PID, working directory, shell and display endpoints. No arbitrary environment disclosure or implicit elevation.",
                        objectSchema(new JSONObject().put("sessionId", session), "sessionId")))
                .put(actionTool("ui.prepare", "Enable Linux accessibility", "Explicitly enable the selected session's accessibility service and screen-reader status. Does not restart applications or promise they expose a tree.",
                        objectSchema(new JSONObject().put("sessionId", session), "sessionId")))
                .put(actionTool("linux.launch", "Launch Linux application", "Launch the exact argv in the selected guest session/user, not in the sandbox of an existing application. No shell expansion, added flags, toolkit detection, accessibility activation or restart. Supply any required accessibility flags explicitly; use flatpak run or snap run in argv for containers. Requires shell permission, independently of ui.prepare.",
                        objectSchema(new JSONObject().put("sessionId", session)
                                .put("argv", arrayProperty("Executable and arguments. 1-128 strings; argv plus environment limited to 65536 characters.", stringProperty("Argument.")))
                                .put("environment", new JSONObject().put("type", "object").put("maxProperties", 32)
                                        .put("additionalProperties", stringProperty("Explicit environment value; inherited environment otherwise unchanged."))), "sessionId", "argv")));
        for (String operation : java.util.List.of("list", "introspect", "call", "subscribe", "events", "release")) {
            JSONObject properties = new JSONObject().put("sessionId", session)
                    .put("bus", enumProperty("Default session. Accessibility resolves through org.a11y.Bus in this guest only.", "session", "system", "accessibility"))
                    .put("timeoutMillis", integerProperty("1-10000 ms, default 3000."));
            java.util.ArrayList<String> required = new java.util.ArrayList<>(java.util.List.of("sessionId"));
            if (operation.equals("call") || operation.equals("introspect")) {
                properties.put("destination", stringProperty("D-Bus unique or well-known destination.")).put("path", stringProperty("D-Bus object path."));
                required.add("destination"); required.add("path");
            }
            if (operation.equals("call")) {
                properties.put("interface", stringProperty("D-Bus interface.")).put("member", stringProperty("Method name."))
                        .put("arguments", arrayProperty("Typed values {type: signature, value: scalar or array of typed values}. Scalars are strings (including 64-bit integers), booleans or numbers. Variants contain one typed value. UNIX_FD uses a retained fd:N handle from this same session; release explicitly.",
                                objectSchema(new JSONObject().put("type", stringProperty("Single D-Bus signature."))
                                        .put("value", new JSONObject()), "type", "value")));
                required.add("interface"); required.add("member");
            }
            if (operation.equals("subscribe")) { properties.put("rule", stringProperty("D-Bus signal match rule, up to 4096 characters. Normal bus policy applies; not a privileged monitor.")); required.add("rule"); }
            if (operation.equals("events")) properties.put("after", integerProperty("Last received sequence, default 0. Overflow explicitly means events were lost."))
                    .put("wait", booleanProperty("Wait for an event up to timeoutMillis; default false. Returns session events across its subscribed buses."));
            if (operation.equals("release")) properties.put("subscriptionId", stringProperty("Subscription to remove; excludes fd."))
                    .put("fd", stringProperty("Retained UNIX_FD handle to close; excludes subscriptionId."));
            JSONObject input = objectSchema(properties, required.toArray(String[]::new));
            if (operation.equals("release")) input.put("oneOf", eitherField("subscriptionId", "fd"));
            tools.put(actionTool("dbus." + operation, "Linux D-Bus " + operation,
                    "Typed diagnostic access to the selected guest bus. Requires shell permission, including observation because arbitrary services can expose private data. No host-bus fallback. Connections die with the guest agent. Limits: 1 MiB frame, 16384 values, depth 32, 64 retained FDs, 32 explicit subscriptions. Release resources when done.",
                    input));
        }
    }

    private static JSONObject transferFields() throws JSONException {
        return new JSONObject().put("transferId", stringProperty("Client-generated unique id, 16-64 letters, digits, hyphens or underscores. Reuse only for retries of the same transfer."))
                .put("consoleSessionId", stringProperty("Optional app or shell host console. Requires shell permission. Repeat on each request; after reconnect use the same executor and UID. Omit for default shell files."));
    }

    private static void addTransferTools(JSONArray tools) throws JSONException {
        tools.put(actionTool("files.upload_begin", "Begin upload",
                "Create a resumable upload for an ordinary writable file. No destination is published until commit; idempotent for this transferId. Omit consoleSessionId for app.update.",
                objectSchema(transferFields().put("path", stringProperty("Absolute destination path."))
                        .put("size", integerProperty("Exact file length in bytes."))
                        .put("sha256", stringProperty("Expected SHA-256 digest."))
                        .put("overwrite", booleanProperty("Explicitly replace an existing ordinary file on commit; default false.")),
                        "transferId", "path", "size", "sha256")))
                .put(actionTool("files.upload_chunk", "Upload chunk", "Write up to 128 KiB. Repeating acknowledged bytes is safe; different bytes or gaps are rejected.",
                        objectSchema(transferFields().put("offset", integerProperty("Acknowledged byte offset."))
                                .put("data", stringProperty("Base64-encoded binary chunk.")), "transferId", "offset", "data")))
                .put(readTool("files.upload_status", "Upload status", "Read acknowledged upload position after reconnecting.",
                        objectSchema(transferFields(), "transferId")))
                .put(actionTool("files.upload_commit", "Commit upload", "Verify size and SHA-256, then publish the file. Retrying a completed commit does not rewrite the destination.",
                        objectSchema(transferFields(), "transferId")))
                .put(destructiveTool("files.upload_abort", "Abort upload", "Delete only the verified incomplete upload file. A committed destination is never deleted.",
                        objectSchema(transferFields(), "transferId")))
                .put(readTool("files.download_begin", "Begin download", "Snapshot an ordinary readable file and its SHA-256. Download sessions survive reconnection and app restart.",
                        objectSchema(transferFields().put("path", stringProperty("Absolute source path.")), "transferId", "path")))
                .put(readTool("files.download_chunk", "Download chunk", "Read a bounded file range. Rejects changed files; the client must verify the final SHA-256.",
                        objectSchema(transferFields().put("offset", integerProperty("Byte offset."))
                                .put("length", integerRangeProperty("Chunk bytes; default 131072.", 1, 131072)), "transferId", "offset")))
                .put(actionTool("files.download_finish", "Finish download", "Release a download session after verifying the local file; never modifies the source.",
                        objectSchema(transferFields(), "transferId")));
    }

    private static JSONObject pointerPosition() throws JSONException {
        return new JSONObject().put("x", integerRangeProperty("Target pixel X.", 0, 32768))
                .put("y", integerRangeProperty("Target pixel Y.", 0, 32768));
    }

    private static JSONObject waitSchema() throws JSONException {
        return objectSchema(new JSONObject()
                        .put("condition", enumProperty(
                                "Condition to observe.",
                                "desktop_active", "desktop_inactive",
                                "display_present", "display_absent",
                                "task_present", "task_absent",
                                "task_windowing_mode", "task_focused",
                                "task_bounds", "app_ready", "app_crashed",
                                "app_not_responding",
                                "system_dialog_visible",
                                "input_ready", "pointer_ready", "ui_visible",
                                "ui_element_state", "popup_state",
                                "taskbar_visible",
                                "wallpaper_rendered", "self_test_finished", "graphics_ready", "graphics_session_absent",
                                "graphics_window_present", "graphics_window_absent", "graphics_host_attached", "graphics_window_state",
                                "graphics_family_present", "graphics_family_absent", "graphics_output_ready",
                                "shell_surface_present", "shell_surface_absent", "task_state"))
                        .put("sessionId", stringProperty("Exact graphical session ID for graphics conditions or shell surface filter."))
                        .put("windowId", integerProperty("Native graphical window ID, not Android task id. Omit for graphics_window_present to await any mapped client; zero selects a whole-desktop viewer for host/state conditions."))
                        .put("parentWindowId", integerProperty("Native parent ID for graphics_window_present. Zero selects parentless catalog windows; a positive ID selects direct dependents in the same session. Omit for any parent."))
                        .put("windowTitle", stringProperty("Optional exact client title for graphics_window_present, at most 4096 characters. Catalog observation, not proof of rendered pixels or document contents."))
                        .put("memberId", integerProperty("Native family-member ID from graphics.inspect_window for graphics_family_present/absent; windowId selects the inspected owner. Absence means no mapped match in a complete family."))
                        .put("memberType", stringProperty("Native member type from graphics.inspect_window for graphics_family_present/absent, such as dialog (X11) or popup (Wayland). Exact match; may be combined with memberId."))
                        .put("memberParentId", integerProperty("Optional direct native transient parent (X11) or surface parent (Wayland) for graphics_family conditions. Combine with memberId or memberType."))
                        .put("workspaceId", stringProperty("Workspace residency ID for shell-surface conditions or task_state."))
                        .put("surfaceId", stringProperty("Optional exact shell surface identity from inspect_workspace."))
                        .put("state", enumProperty("Confirmed state for task_state or graphics_window_state; enabled supplies the expected value.", "fullscreen", "maximized", "concealed"))
                        .put("taskId", integerProperty(
                                "Task id for task or application conditions."))
                        .put("package", stringProperty(
                                "Optional package filter for a system dialog."))
                        .put("mode", enumProperty(
                                "Expected task mode.",
                                "windowed", "freeform", "fullscreen"))
                        .put("displayId", integerProperty(
                                "Display id for display conditions and optional task scope. "
                                        + "task_absent without a display id checks global absence; "
                                        + "with a display id it checks absence on that display."))
                        .put("bounds", boundsProperty(
                                "Expected task bounds."))
                        .put("tolerance", integerProperty(
                                "Allowed coordinate difference in pixels."))
                        .put("element", enumProperty(
                                "UI element for ui_visible.",
                                "taskbar", "start", "popup", "wallpaper",
                                "touchpad", "control_panel"))
                        .put("elementId", stringProperty(
                                "Stable id for ui_element_state."))
                        .put("visible", booleanProperty(
                                "Expected visibility; defaults to true."))
                        .put("enabled", booleanProperty(
                                "Optional expected enabled state."))
                        .put("focused", booleanProperty(
                                "Optional expected focused state."))
                        .put("selected", booleanProperty(
                                "Optional expected selected state."))
                        .put("popupTitle", stringProperty(
                                "Exact title required for a visible popup."))
                        .put("timeoutMillis", integerProperty(
                                "Timeout from 1 to 60000 milliseconds."))
                        .put("runId", integerProperty(
                                "Exact run id required for self_test_finished.")),
                "condition");
    }

    private static void addShellTools(final JSONArray tools)
            throws JSONException {
        tools.put(readTool(
                        "files.list",
                        "List files",
                        "List a directory through the same shell file service used by Files.",
                        objectSchema(new JSONObject()
                                        .put("path", stringProperty(
                                                "Absolute directory path."))
                                        .put("cursor", stringProperty(
                                                "Cursor from the previous page."))
                                        .put("limit", integerProperty(
                                                "Page size from 1 to 200."))
                                        .put("showHidden", booleanProperty(
                                                "Include hidden entries."))
                                        .put("sort", enumProperty(
                                                "Sort field.", "name",
                                                "modified", "size"))
                                        .put("order", enumProperty(
                                                "Sort order.", "ascending",
                                                "descending")),
                                "path")))
                .put(readTool(
                        "files.stat",
                        "Read file information",
                        "Read metadata for one shell-visible file or directory.",
                        pathSchema()))
                .put(actionTool(
                        "files.create",
                        "Create file entry",
                        "Create a file or directory through the shared Files backend.",
                        objectSchema(new JSONObject()
                                        .put("parent", stringProperty(
                                                "Absolute parent directory."))
                                        .put("name", stringProperty(
                                                "New entry name."))
                                        .put("directory", booleanProperty(
                                                "Create a directory.")),
                                "parent", "name")))
                .put(actionTool(
                        "files.rename",
                        "Rename file entry",
                        "Rename a file or directory through the shared Files backend.",
                        objectSchema(new JSONObject()
                                        .put("path", stringProperty(
                                                "Absolute source path."))
                                        .put("newName", stringProperty(
                                                "New entry name.")),
                                "path", "newName")))
                .put(actionTool(
                        "console.open",
                        "Open headless shell session",
                        "Open a persistent non-PTY console. Select backend for a host console (default shell), or linuxSessionId from linux.list to retain a connected Linux session's user, namespaces and display environment. Does not start or switch distributions.",
                        objectSchema(new JSONObject().put(
                                "directory", stringProperty(
                                        "Initial absolute working directory; defaults to the selected environment."))
                                .put("backend", enumProperty("Executor for a new host console; default shell. Do not combine with linuxSessionId.", "app", "shell", "termux"))
                                .put("linuxSessionId", stringProperty("Exact connected Linux session; omit for a host console.")))
                                .put("not", requiredOnly("backend", "linuxSessionId"))))
                .put(readTool("console.list", "List headless consoles", "List retained console identities, environment and current directory.", emptySchema()))
                .put(actionTool("console.cancel", "Cancel console command", "Cancel the current command and its owned jobs. Retain the console id; the next command starts a fresh shell in the same captured environment and last known directory.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Console session id."))
                                .put("operationId", stringProperty("Only cancel this exact active command.")), "sessionId")))
                .put(actionTool(
                        "console.execute",
                        "Execute headless shell command",
                        "Execute in a persistent non-PTY shell. Supply operationId to return immediately; use get_operation after reconnect. Otherwise wait for exit, optionally sending stdout to a terminal or pane. One command per console. Close cancels it. Never replay an interrupted command automatically.",
                        objectSchema(new JSONObject()
                                        .put("sessionId", stringProperty(
                                                "Console session id."))
                                        .put("command", stringProperty(
                                                "Shell command."))
                                        .put("operationId", stringProperty("Unique client ID, 16-64 letters, digits, underscores or hyphens. Asynchronous text capture only."))
                                        .put("stdout", objectSchema(new JSONObject()
                                                .put("terminalId", stringProperty("Retained terminal destination; exclusive with tmuxTarget."))
                                                .put("tmuxTarget", stringProperty("Exact target from tmux.panes; exclusive with terminalId. PNG requires tmux allow-passthrough."))
                                                .put("mimeType", enumProperty("Omit for raw terminal bytes; image/png encodes Kitty.", "image/png")))
                                                .put("oneOf", eitherField("terminalId", "tmuxTarget"))),
                                "sessionId", "command").put("not", requiredOnly("operationId", "stdout"))))
                .put(readTool(
                        "console.status",
                        "Get console session",
                        "Read the working directory, executor and current command ownership.",
                        sessionSchema()))
                .put(destructiveTool(
                        "console.close",
                        "Close console session",
                        "Close one persistent automation console session.",
                        sessionSchema()))
                .put(actionTool(
                        "terminal.open",
                        "Open terminal window",
                        "Create a terminal session and show it on the phone, a selected display, or the active desktop.",
                        objectSchema(toolPlacementProperties()
                                .put("directory", stringProperty(
                                        "Initial absolute working directory."))
                                .put("command", stringProperty(
                                        "Optional command to run after the terminal is ready."))
                                .put("backend", enumProperty(
                                        "PTY execution environment.",
                                        "app", "shell", "termux")))))
                .put(readTool(
                        "terminal.list",
                        "List terminal sessions",
                        "List retained terminal sessions, including detached sessions. A taskId of -1 means no attached window.",
                        emptySchema()))
                .put(actionTool("terminal.attach", "Show terminal session",
                        "Attach an existing terminal session to a window without restarting its process.",
                        objectSchema(toolPlacementProperties().put("terminalId",
                                stringProperty("Existing terminal session id.")), "terminalId")))
                .put(actionTool("terminal.detach", "Detach terminal window",
                        "Detach a window: ordinary PTYs and transcripts remain; a managed tmux client disconnects while its server session remains.", terminalSchema()))
                .put(readTool(
                        "terminal.status",
                        "Get terminal status",
                        "Read task, process, title, directory, shell command marks, progress, notifications and visible-screen hyperlinks.",
                        terminalSchema()))
                .put(readTool(
                        "terminal.read",
                        "Read terminal screen",
                        "Read the viewport, bounded transcript or shell-marked command output. Missing or expired command output returns available=false.",
                        objectSchema(new JSONObject()
                                        .put("terminalId", stringProperty(
                                                "Interactive terminal id."))
                                        .put("scope", enumProperty(
                                                "Text region to read.",
                                                "viewport", "transcript", "command"))
                                        .put("commandId", integerProperty("Command id from terminal.status; required only with scope=command."))
                                        .put("maxChars", integerProperty(
                                                "Maximum returned characters, up to 65536.")),
                                "terminalId")))
                .put(actionTool(
                        "terminal.write",
                        "Write terminal input",
                        "Write text directly to an interactive terminal PTY.",
                        objectSchema(new JSONObject()
                                        .put("terminalId", stringProperty(
                                                "Interactive terminal id."))
                                        .put("text", stringProperty(
                                                "Text or terminal control sequence.")),
                                "terminalId", "text")))
                .put(actionTool(
                        "terminal.send_key",
                        "Send terminal key",
                        "Send a semantic keyboard key with optional modifiers to an interactive terminal.",
                        objectSchema(new JSONObject()
                                        .put("terminalId", stringProperty(
                                                "Interactive terminal id."))
                                        .put("key", stringProperty(
                                                "Android key name such as ENTER, C, ESC, or UP."))
                                        .put("ctrl", booleanProperty(
                                                "Hold Control."))
                                        .put("alt", booleanProperty(
                                                "Hold Alt."))
                                        .put("shift", booleanProperty(
                                                "Hold Shift.")),
                                "terminalId", "key")))
                .put(destructiveTool(
                        "terminal.close",
                        "End terminal session",
                        "End one terminal session. Its window remains available for another session.",
                        terminalSchema()))
                .put(readTool(
                        "tmux.list",
                        "List tmux sessions",
                        "List persistent tmux sessions inside Termux on demand; tmux may be unavailable.",
                        emptySchema()))
                .put(actionTool("terminal.emit", "Emit terminal output",
                        "Write output bytes to a live terminal's slave PTY, not keyboard input. Does not require a window or Desktop. "
                                + "For output inside tmux use tmux.emit instead. Output shares terminal state and may be overwritten. "
                                + "Supply exactly one of UTF-8 text or dataBase64 (1..65536 decoded bytes); wait for each receipt before the next chunk. "
                                + "Non-idempotent: never automatically retry an unconfirmed or partial write.",
                        outputBytesSchema("terminalId", "Retained terminal id from terminal.list.")))
                .put(readTool("tmux.panes", "List tmux output targets",
                        "List live writable panes on the selected Termux package's default tmux server, including detached sessions. "
                                + "Targets identify the pane process and reject stale selections. No Desktop or terminal window required.",
                        objectSchema(new JSONObject().put("sessionId", stringProperty("Optional session id from tmux.list; omitted lists all sessions.")))))
                .put(actionTool("tmux.emit", "Emit tmux pane output",
                        "Write bytes to the selected pane's slave PTY as a peer application writer, before tmux parses them. "
                                + "Not keyboard input, an overlay or a separate pane. Output may be overwritten by the running application. "
                                + "Supply exactly one of UTF-8 text or dataBase64 (1..65536 decoded bytes); wait for each receipt before the next chunk. "
                                + "Non-idempotent: never automatically retry an unconfirmed or partial write. Graphics depend on tmux protocol support/configuration.",
                        outputBytesSchema("target", "Opaque live target from tmux.panes; never construct or reuse after it disappears.")))
                .put(actionTool(
                        "tmux.open",
                        "Open tmux session",
                        "Open an existing tmux session by id, or open/create one by name, in a visible Termux Console.",
                        objectSchema(toolPlacementProperties()
                                .put("sessionId", stringProperty(
                                        "Existing tmux session id from tmux.list."))
                                .put("name", stringProperty(
                                        "Persistent tmux session name to open or create.")))));
    }

    private static JSONObject pathSchema() throws JSONException {
        return objectSchema(new JSONObject().put(
                "path", stringProperty("Absolute shell path.")), "path");
    }

    private static JSONObject outputBytesSchema(String target, String description) throws JSONException {
        return objectSchema(new JSONObject().put(target, stringProperty(description))
                .put("text", stringProperty("UTF-8 output, including ANSI/OSC controls; exclusive with dataBase64."))
                .put("dataBase64", stringProperty("Base64-encoded raw output bytes; exclusive with text.")), target)
                .put("oneOf", eitherField("text", "dataBase64"));
    }

    private static JSONObject toolPlacementProperties() throws JSONException {
        return activityPlacementProperties()
                .put("uniqueId", stringProperty("Optional stable display identity to reject a stale selection."));
    }

    private static JSONObject activityPlacementProperties() throws JSONException {
        return new JSONObject().put("placement", enumProperty(
                        "auto uses Desktop on the destination when present, otherwise independent placement; display and phone always launch independently of Desktop.",
                        "auto", "phone", "display", "desktop"))
                .put("displayId", integerProperty("Destination display, including 0; defaults to active Desktop or phone. Required for display placement."));
    }

    private static JSONObject sessionSchema() throws JSONException {
        return objectSchema(new JSONObject().put(
                "sessionId", stringProperty("Console session id.")),
                "sessionId");
    }

    private static JSONObject terminalSchema() throws JSONException {
        return objectSchema(new JSONObject().put(
                "terminalId", stringProperty("Interactive terminal id.")),
                "terminalId");
    }

    private static JSONObject pixelSampleSchema() throws JSONException {
        final JSONObject point = objectSchema(new JSONObject()
                        .put("x", integerProperty("Horizontal coordinate."))
                        .put("y", integerProperty("Vertical coordinate.")),
                "x", "y");
        return objectSchema(new JSONObject()
                        .put("displayId", integerProperty(
                                "Optional live display id; defaults to the desktop display, or the phone when inactive."))
                        .put("points", arrayProperty(
                                "Coordinates to sample.", point)),
                "points");
    }

    private static JSONObject appTargetSchema(final boolean actionId)
            throws JSONException {
        final JSONObject properties = new JSONObject()
                .put("appIdentity", stringProperty("Profile-scoped identity returned by list_apps."))
                .put("component", stringProperty(
                        "Optional flattened activity component."));
        if (actionId) {
            final JSONObject placement = activityPlacementProperties();
            properties.put("placement", placement.get("placement"))
                    .put("displayId", placement.get("displayId"))
                    .put("mode", enumProperty("Launch mode; independent windowed requires Shell and supporting firmware (not stock Nubia).",
                            "auto", "windowed", "fullscreen"));
            properties.put("actionId", stringProperty(
                    "Action id returned by list_app_actions."));
            return objectSchema(properties, "appIdentity", "actionId");
        }
        return objectSchema(properties, "appIdentity");
    }

    private static JSONObject intentSchema(final boolean includeKind)
            throws JSONException {
        final JSONObject properties = activityPlacementProperties()
                .put("name", stringProperty("Display name for Activity launches."))
                .put("intentUri", stringProperty(
                        "Raw Android Intent URI used as the base request."))
                .put("action", stringProperty("Android Intent action."))
                .put("dataUri", stringProperty("Android Intent data URI."))
                .put("mimeType", stringProperty("Android MIME type."))
                .put("package", stringProperty("Optional target package."))
                .put("component", stringProperty(
                        "Optional flattened target component."))
                .put("categories", arrayProperty(
                        "Intent categories.", stringProperty("Category name.")))
                .put("extras", openObjectProperty(
                        "Scalar, array, or nested scalar Intent extras."))
                .put("flags", integerProperty(
                        "Complete numeric Intent flags value."))
                .put("flagNames", arrayProperty(
                        "Portable symbolic Intent flags.",
                        stringProperty("Symbolic flag name.")))
                .put("mode", enumProperty(
                        "Activity launch mode.",
                        "auto", "windowed", "fullscreen"))
                .put("instance", enumProperty(
                        "Task instance policy.", "reuse", "new"))
                .put("preferredTaskId", integerProperty(
                        "Existing task to receive the action when instance is reuse."))
                .put("bounds", relativeBoundsProperty(
                        "Initial bounds within the work area, or display bounds without Desktop; requires windowed mode."))
                .put("chooser", booleanProperty(
                        "Wrap an Activity request in the Android chooser."))
                .put("chooserTitle", stringProperty(
                        "Optional Android chooser title."))
                .put("expectResult", booleanProperty(
                        "Create an asynchronous Activity result request."))
                .put("foreground", booleanProperty(
                        "Use startForegroundService for service requests."))
                .put("limit", integerProperty(
                        "Maximum handlers returned by discovery."));
        if (includeKind) {
            properties.put("kind", enumProperty(
                    "Android component kind.",
                    "activity", "broadcast", "service"));
        }
        return objectSchema(properties);
    }

    private static JSONObject openUriSchema() throws JSONException {
        return objectSchema(activityPlacementProperties()
                        .put("uri", stringProperty("URI to open."))
                        .put("mimeType", stringProperty("Optional MIME type."))
                        .put("package", stringProperty("Optional target package."))
                        .put("component", stringProperty(
                                "Optional flattened Activity component."))
                        .put("mode", enumProperty(
                                "Launch mode.", "auto", "windowed", "fullscreen"))
                        .put("instance", enumProperty(
                                "Task instance policy.", "reuse", "new"))
                        .put("preferredTaskId", integerProperty(
                                "Existing task to receive the action."))
                        .put("bounds", relativeBoundsProperty(
                                "Initial bounds within the work area, or display bounds without Desktop; requires windowed mode."))
                        .put("chooser", booleanProperty("Show Android chooser."))
                        .put("chooserTitle", stringProperty("Chooser title."))
                        .put("expectResult", booleanProperty(
                                "Create an asynchronous Activity result request.")),
                "uri");
    }

    private static JSONObject openFileSchema() throws JSONException {
        final JSONObject schema = objectSchema(activityPlacementProperties()
                .put("path", stringProperty("Absolute shell file path."))
                .put("uri", stringProperty("Existing content URI."))
                .put("mimeType", stringProperty("Optional MIME type."))
                .put("operation", enumProperty(
                        "File operation.", "view", "edit"))
                .put("writable", booleanProperty(
                        "Grant write access when available."))
                .put("package", stringProperty("Optional target package."))
                .put("component", stringProperty(
                        "Optional flattened Activity component."))
                .put("mode", enumProperty(
                        "Launch mode.", "auto", "windowed", "fullscreen"))
                .put("instance", enumProperty(
                        "Task instance policy.", "reuse", "new"))
                .put("preferredTaskId", integerProperty(
                        "Existing task to receive the action."))
                .put("bounds", relativeBoundsProperty(
                        "Initial bounds within the work area, or display bounds without Desktop; requires windowed mode."))
                .put("chooser", booleanProperty("Show Android chooser."))
                .put("chooserTitle", stringProperty("Chooser title."))
                .put("expectResult", booleanProperty(
                        "Create an asynchronous Activity result request.")));
        return schema.put("oneOf", eitherField("path", "uri"));
    }

    private static JSONObject shareSchema() throws JSONException {
        final JSONObject schema = objectSchema(activityPlacementProperties()
                .put("text", stringProperty("Optional shared text."))
                .put("subject", stringProperty("Optional shared subject."))
                .put("files", arrayProperty(
                        "Absolute shell paths or content URIs.",
                        stringProperty("File path or content URI."))
                        .put("maxItems", AndroidContentPayload.MAX_URI_ITEMS))
                .put("mimeType", stringProperty("Optional shared MIME type."))
                .put("package", stringProperty("Optional target package."))
                .put("component", stringProperty(
                        "Optional flattened Activity component."))
                .put("mode", enumProperty(
                        "Launch mode.", "auto", "windowed", "fullscreen"))
                .put("instance", enumProperty(
                        "Task instance policy.", "reuse", "new"))
                .put("preferredTaskId", integerProperty(
                        "Existing task to receive the action."))
                .put("bounds", relativeBoundsProperty(
                        "Initial bounds within the work area, or display bounds without Desktop; requires windowed mode."))
                .put("chooser", booleanProperty("Show Android chooser."))
                .put("chooserTitle", stringProperty("Chooser title.")));
        return schema.put("anyOf", eitherField("text", "files"));
    }

    private static JSONObject androidActionSchema() throws JSONException {
        return objectSchema(activityPlacementProperties()
                        .put("actionId", enumProperty(
                                "Stable Android action id.",
                                AndroidDesktopActionCatalog.ids()))
                        .put("mimeType", stringProperty(
                                "Document MIME type."))
                        .put("multiple", booleanProperty(
                                "Allow multiple documents."))
                        .put("suggestedName", stringProperty(
                                "Suggested created document name."))
                        .put("appIdentity", stringProperty(
                                "Profile-scoped application identity for app-details."))
                        .put("listenerComponent", stringProperty(
                                "Notification listener component."))
                        .put("mode", enumProperty(
                                "Launch mode.", "auto", "windowed", "fullscreen"))
                        .put("instance", enumProperty(
                                "Task instance policy.", "reuse", "new"))
                        .put("preferredTaskId", integerProperty(
                                "Existing task to receive the action."))
                        .put("bounds", relativeBoundsProperty(
                                "Initial bounds within the work area, or display bounds without Desktop; requires windowed mode.")),
                "actionId");
    }

    private static JSONObject relativeBoundsProperty(
            final String description) throws JSONException {
        return objectSchema(new JSONObject()
                        .put("x", integerProperty(
                                "Horizontal position on a 0..10000 scale."))
                        .put("y", integerProperty(
                                "Vertical position on a 0..10000 scale."))
                        .put("width", integerProperty(
                                "Width on a 1..10000 scale."))
                        .put("height", integerProperty(
                                "Height on a 1..10000 scale.")),
                "x", "y", "width", "height")
                .put("description", description);
    }

    private static JSONObject notificationActionSchema() throws JSONException {
        return objectSchema(activityPlacementProperties()
                        .put("key", stringProperty(
                                "Opaque notification key from list_notifications."))
                        .put("operation", enumProperty(
                                "Notification operation.",
                                "open", "action", "dismiss"))
                        .put("actionIndex", integerProperty(
                                "Action index from list_notifications.")),
                "key");
    }

    private static JSONObject desktopEntrySchema() throws JSONException {
        return objectSchema(activityPlacementProperties()
                .put("source", enumProperty("File authority; defaults to desktop. Termux requires an exact catalog path.",
                        "desktop", "termux", "guest"))
                .put("desktopPath", stringProperty(
                        "Absolute .desktop file path."))
                .put("mode", enumProperty("Launch mode; independent windowed requires Shell and supporting firmware (not stock Nubia).", "auto", "windowed", "fullscreen"))
                .put("instance", enumProperty("Instance policy.", "reuse", "new"))
                .put("bounds", relativeBoundsProperty("Initial managed window bounds."))
                .put("files", arrayProperty(
                        "File arguments for Desktop Entry field codes.",
                        stringProperty("Absolute file path."))),
                "desktopPath");
    }

    private static JSONObject appFunctionSearchSchema() throws JSONException {
        return objectSchema(new JSONObject()
                .put("package", stringProperty("Optional target package."))
                .put("functionId", stringProperty(
                        "Optional function id; package is also required."))
                .put("schemaCategory", stringProperty(
                        "Optional App Function schema category."))
                .put("schemaName", stringProperty(
                        "Optional App Function schema name."))
                .put("minSchemaVersion", integerProperty(
                        "Optional minimum schema version."))
                .put("timeoutMillis", integerProperty(
                        "Bounded operation timeout, up to 60000 ms.")));
    }

    private static JSONObject appFunctionExecuteSchema() throws JSONException {
        return objectSchema(new JSONObject()
                        .put("package", stringProperty("Target package."))
                        .put("functionId", stringProperty(
                                "Published App Function identifier."))
                        .put("parameters", openObjectProperty(
                                "GenericDocument properties, optionally with namespace, id, schemaType, and a properties object. An explicit properties field must be an object; names inside it are properties, not metadata. Arrays must contain one value type; integers and floating-point numbers cannot be mixed. Null array elements are unsupported."))
                        .put("timeoutMillis", integerProperty(
                                "Bounded operation timeout, up to 60000 ms.")),
                "package", "functionId");
    }

    private static JSONObject taskIdSchema() throws JSONException {
        return objectSchema(new JSONObject().put(
                "taskId", integerProperty("Android task id.")), "taskId");
    }

    private static JSONObject readTool(
            final String name,
            final String title,
            final String description,
            final JSONObject schema) throws JSONException {
        return tool(name, title, description, schema,
                true, false, true);
    }

    private static JSONObject actionTool(
            final String name,
            final String title,
            final String description,
            final JSONObject schema) throws JSONException {
        return tool(name, title, description, schema,
                false, false, false);
    }

    private static JSONObject destructiveTool(
            final String name,
            final String title,
            final String description,
            final JSONObject schema) throws JSONException {
        return tool(name, title, description, schema,
                false, true, false);
    }

    private static JSONObject tool(
            final String name,
            final String title,
            final String description,
            final JSONObject schema,
            final boolean readOnly,
            final boolean destructive,
            final boolean idempotent) throws JSONException {
        return new JSONObject()
                .put("name", name)
                .put("title", title)
                .put("description", description)
                .put("inputSchema", schema)
                .put("annotations", new JSONObject()
                        .put("readOnlyHint", readOnly)
                        .put("destructiveHint", destructive)
                        .put("idempotentHint", idempotent)
                        .put("openWorldHint", false));
    }

    private static JSONObject resultSchema(final String toolName)
            throws JSONException {
        final JSONObject error = new JSONObject()
                .put("type", new JSONArray().put("object").put("null"))
                .put("properties", new JSONObject()
                        .put("code", stringProperty(
                                "Stable machine-readable error code."))
                        .put("retryable", booleanProperty(
                                "Whether retrying after state changes can help; not a general replay guarantee. OUTCOME_UNKNOWN permits replay only when observation.safeToRetry is true."))
                        .put("observation", new JSONObject()
                                .put("type", "object")
                                .put("additionalProperties", true)));
        return objectSchema(new JSONObject()
                        .put("success", new JSONObject()
                                .put("type", "boolean"))
                        .put("message", stringProperty("Result message."))
                        .put("data", dataSchema(toolName))
                        .put("error", error),
                "success", "message", "data", "error");
    }

    private static JSONObject graphicalSessionSchema() throws JSONException {
        return openObjectProperty("Retained session; no startup credentials or commands.").put("properties", new JSONObject()
                .put("sessionId", stringProperty("Process-local session identity."))
                .put("protocol", enumProperty("Protocol.", "x11", "wayland"))
                .put("name", stringProperty("Session title."))
                .put("state", stringProperty("Lifecycle state."))
                .put("ready", booleanProperty("Server is ready."))
                .put("error", stringProperty("Last failure, empty otherwise."))
                .put("executor", enumProperty("Captured command backend.", "app", "termux", "shell"))
                .put("executorUid", integerProperty("Command UID."))
                .put("serverUid", integerProperty("Server UID; not implicitly elevated."))
                .put("wholeDesktop", booleanProperty("Accepts windowId=0 for a retained whole-desktop viewer."))
                .put("scalePercent", integerProperty("Linux interface scale relative to the automatic host scale; 100 is automatic."))
                .put("scalePersistent", booleanProperty("Scale is saved for this launcher's executor and source path."))
                .put("windows", graphicalWindowsSchema()).put("hosts", graphicalHostsSchema())
                .put("offscreen", openObjectProperty("enabled, error, coordinateSpace and outputs with windowId, width, height, ready, frameSequence, error."))
                .put("closeRequested", booleanProperty("Waiting for clients to close normally; no forced timeout."))
                .put("shellIntegration", openObjectProperty("available, workspaceId, displayId and error."))
                .put("protocolDetails", openObjectProperty("Protocol-specific diagnostics; X11 display, dpi, application and fileEnvironment.")));
    }

    private static JSONObject graphicalWindowsSchema() throws JSONException {
        return arrayProperty("Native toplevel catalog, not Android tasks or semantic widgets.",
                openObjectProperty("Native window.").put("properties", new JSONObject()
                        .put("windowId", integerProperty("Session-scoped native identity."))
                        .put("parentWindowId", integerProperty("Native parent, or zero."))
                        .put("title", stringProperty("Client title."))
                        .put("appId", stringProperty("Native application identity."))
                        .put("mapped", booleanProperty("Native mapping, not proof of unobscured pixels."))
                        .put("role", stringProperty("Client role."))
                        .put("width", integerProperty("Client-published layout width; inspection returns current native bounds."))
                        .put("height", integerProperty("Client-published layout height; inspection returns current native bounds."))
                        .put("constraints", openObjectProperty("Native minWidth/minHeight/maxWidth/maxHeight and paired base/increment/aspect resize rules."))
                        .put("fullscreen", openObjectProperty("serial, requested boolean, actual boolean or null when unavailable."))
                        .put("maximization", openObjectProperty("serial, requested and actual axes: none, horizontal, vertical, both; actual may be null."))
                        .put("interaction", openObjectProperty("Native request serial, pending action (none/activate/minimize) and attention; observed Android state is in hosts."))
                        .put("protocolDetails", openObjectProperty("Additional protocol-specific metadata."))));
    }

    private static JSONObject graphicalHostsSchema() throws JSONException {
        return arrayProperty("Live Android hosts from the session-owned presentation registry.",
                openObjectProperty("Host observation.").put("properties", new JSONObject()
                        .put("taskId", integerProperty("Android task identity for focus, capture and placement."))
                        .put("displayId", integerProperty("Android display."))
                        .put("windowId", integerProperty("Borrowed native identity; X11 whole-desktop viewers use zero, Wayland desktop viewers expose the nested compositor toplevel."))
                        .put("wholeDesktop", booleanProperty("Closure detaches viewer without closing clients."))
                        .put("attached", booleanProperty("Content View attached; not pixel readiness."))
                        .put("focused", booleanProperty("Android Activity window focus."))
                        .put("managed", booleanProperty("Managed ownership, null when not observable.").put("type", new JSONArray().put("boolean").put("null")))
                        .put("workspaceId", nullableStringProperty("Managed workspace residency, otherwise null."))
                        .put("state", openObjectProperty("Confirmed managed fullscreen/maximized/concealed/active, or null when unavailable.").put("type", new JSONArray().put("object").put("null")))
                        .put("content", openObjectProperty("Aspect-fit bounds in android_display_pixels and source width/height; null when unavailable.").put("type", new JSONArray().put("object").put("null")))));
    }

    private static JSONObject dataSchema(final String toolName)
            throws JSONException {
        final JSONObject properties = new JSONObject();
        switch (toolName) {
            case "linux.list":
            case "console.list":
                properties.put("sessions", arrayProperty("Connected or retained sessions.", openObjectProperty("Session identity and context.")));
                break;
            case "linux.inspect":
                properties.put("sessionId", stringProperty("Exact connected Linux identity."))
                        .put("graphicsSessionId", stringProperty("Owning graphical session."))
                        .put("environment", stringProperty("Captured environment identity."))
                        .put("executorUid", integerProperty("Android executor identity."))
                        .put("guestUid", integerProperty("Guest identity, possibly virtualized by its runtime."))
                        .put("agentPid", integerProperty("Agent PID in its guest namespace."))
                        .put("directory", stringProperty("Captured initial directory."))
                        .put("shell", stringProperty("Guest shell."))
                        .put("display", stringProperty("Captured DISPLAY, empty when unset."))
                        .put("waylandDisplay", stringProperty("Captured WAYLAND_DISPLAY, empty when unset."));
                break;
            case "linux.launch":
                properties.put("sessionId", stringProperty("Selected Linux session."))
                        .put("accepted", booleanProperty("Exec succeeded; not application readiness."))
                        .put("pid", integerProperty("PID in the guest namespace."));
                break;
            case "guest.list":
                properties.put("environments", arrayProperty("Named environments.", openObjectProperty("Environment.")
                        .put("properties", new JSONObject().put("name", stringProperty("Library name."))
                                .put("id", stringProperty("Immutable instance identity."))
                                .put("store", stringProperty("Absolute store path captured for launches."))
                                .put("source", stringProperty("Installation source.")))));
                break;
            case "guest.inspect":
                return openObjectProperty("Native image inspection with configuration, identity and backing dependencies.")
                        .put("title", toolName + " data");
            case "guest.launches":
                properties.put("launches", arrayProperty("Live native launch owners.", openObjectProperty("Launch identity, executorUid, guestUid, program and cwd.")));
                break;
            case "guest.stop":
                properties.put("accepted", booleanProperty("Cancellation requested, not completed."))
                        .put("launchId", stringProperty("Exact selected launch identity."));
                break;
            case "guest.start":
            case "guest.status":
            case "guest.cancel":
                properties.put("operationId", stringProperty("Exact process-local operation identity."))
                        .put("instanceId", stringProperty("MagicDesk process retaining this operation."))
                        .put("state", enumProperty("Observed operation state.", "running", "completed", "failed", "cancelled"))
                        .put("revision", integerProperty("Output/lifecycle revision for event-driven observation."))
                        .put("backend", enumProperty("Captured guest executor.", "app", "shell"))
                        .put("executorUid", integerProperty("Captured command identity."))
                        .put("cancelRequested", booleanProperty("Cancellation requested; not proof of completion."))
                        .put("exitCode", nullableIntegerProperty("Command exit code, or null when unobserved."))
                        .put("output", stringProperty("Last 64 KiB of combined command output."))
                        .put("outputBytes", integerProperty("Total output bytes observed."))
                        .put("truncated", booleanProperty("Earlier output was discarded."))
                        .put("error", stringProperty("Transport or execution error."))
                        .put("safeToRetry", booleanProperty("False: inspect committed resources before replaying."));
                break;
            case "appearance.themes":
                properties.put("themes", arrayProperty("Bundled full themes, distinct from style-only presets.",
                        openObjectProperty("Theme.").put("properties", new JSONObject()
                                .put("id", stringProperty("Stable theme id."))
                                .put("name", stringProperty("Display name."))
                                .put("document", openObjectProperty("Resolved appearance definition for global or workspace preview; system colors remain dynamic.")))));
                break;
            case "appearance.get":
            case "appearance.preview":
            case "appearance.confirm":
            case "appearance.cancel":
            case "appearance.apply":
            case "appearance.preset":
            case "appearance.reset":
            case "appearance.import":
                properties.put("document", openObjectProperty("Effective shell definition; system colors remain dynamic."))
                        .put("committed", openObjectProperty("Confirmed configuration, restored after preview cancellation or process restart."))
                        .put("workspaceKey", nullableStringProperty("Selected stable workspace identity; null means global defaults."))
                        .put("workspaceKeys", arrayProperty("Known workspace override or preview keys; not a list of live displays.", stringProperty("Stable workspace key.")))
                        .put("patch", new JSONObject().put("type", new JSONArray().put("object").put("null"))
                                .put("description", "Effective sparse workspace override; null for global scope."))
                        .put("committedPatch", new JSONObject().put("type", new JSONArray().put("object").put("null"))
                                .put("description", "Confirmed sparse workspace override; null for global scope."))
                        .put("previewId", nullableStringProperty("Exact active preview ID, or null."))
                        .put("revision", integerProperty("Process-local configuration revision."))
                        .put("presets", arrayProperty("Built-in style presets.", stringProperty("Preset name.")));
                break;
            case "appearance.export":
                properties.put("path", stringProperty("Actual created ordinary file path."))
                        .put("format", enumProperty("Export format.", "json", "zip"))
                        .put("workspaceKey", nullableStringProperty("Selected stable workspace key or null for global defaults."));
                break;
            case "appearance.prune":
                properties.put("removed", arrayProperty("Removed unused bundle digests.", stringProperty("SHA-256 bundle digest.")))
                        .put("count", integerProperty("Number of removed bundles."));
                break;
            case "appearance.schema":
                properties.put("schema", openObjectProperty("Authoritative JSON Schema."));
                break;
            case "appearance.validate":
                properties.put("document", openObjectProperty("Validated resolved document; not applied."));
                break;
            case "graphics.list":
                properties.put("sessions", arrayProperty("Retained graphical sessions.", graphicalSessionSchema()))
                        .put("workspaces", arrayProperty("Existing Desktop workspaceId/displayId pairs.", openObjectProperty("Workspace residency.")));
                break;
            case "graphics.start":
            case "graphics.execute":
            case "graphics.inspect_session":
            case "graphics.stop":
            case "graphics.set_workspace":
            case "graphics.set_scale":
            case "graphics.close_window":
            case "graphics.detach_viewer":
            case "graphics.set_offscreen":
            case "graphics.close_session":
                if (toolName.equals("graphics.execute")) properties.put("operationId", stringProperty("Receipt for get_operation."));
                if (toolName.equals("graphics.inspect_session")) properties
                        .put("linuxSessions", arrayProperty("Live Linux agent sessions and agentPid.", openObjectProperty("Linux agent.")))
                        .put("androidWindows", arrayProperty("Active private displays with taskId, displayId, outputDisplayId and reportedClient.", openObjectProperty("Hosted Android window.")));
                properties.put("sessionId", stringProperty("Exact retained session ID."))
                        .put("accepted", booleanProperty("Operation dispatched, not completed."))
                        .put("protocol", enumProperty("Display protocol.", "x11", "wayland"))
                        .put("state", stringProperty("Observed lifecycle state."))
                        .put("ready", booleanProperty("Server is ready."))
                        .put("scalePercent", integerProperty("Selected interface scale percentage."))
                        .put("scalePersistent", booleanProperty("Scale is saved for the launcher."))
                        .put("error", stringProperty("Last operation error."))
                        .put("windows", graphicalWindowsSchema()).put("hosts", graphicalHostsSchema())
                        .put("offscreen", openObjectProperty("Offscreen configuration and live outputs."))
                        .put("closeRequested", booleanProperty("Normal client closure requested."))
                        .put("shellIntegration", openObjectProperty("available, workspaceId, displayId and error for the shell binding."));
                break;
            case "graphics.open_window":
                properties.put("accepted", booleanProperty("Android launch accepted."))
                        .put("displayId", integerProperty("Android display ID."))
                        .put("placement", enumProperty("Android ownership.", "desktop", "display"));
                break;
            case "graphics.inspect_window":
                properties.put("sessionId", stringProperty("Exact graphical session id."))
                        .put("windowId", integerProperty("Selected native window id."))
                        .put("found", booleanProperty("Selected window existed in the native observation."))
                        .put("truncated", booleanProperty("Window count or traversal budget was exceeded."))
                        .put("protocol", enumProperty("Native protocol.", "x11", "wayland"))
                        .put("nativeAtomic", booleanProperty("Native nodes came from one event-loop snapshot."))
                        .put("atomicWithHosts", booleanProperty("Whether native and host observations are atomic; false."))
                        .put("coordinateSpace", enumProperty("Native bounds coordinates.", "x11_root", "wayland_surface_family"))
                        .put("screenBounds", openObjectProperty("X screen rectangle."))
                        .put("focus", openObjectProperty("X keyboard focus: kind (window, none, pointer_root, unknown) and windowId."))
                        .put("windows", arrayProperty("Native family windows/surfaces with IDs, relationships, type, bounds and flags.", openObjectProperty("Native node, not a semantic widget.")))
                        .put("catalog", graphicalWindowsSchema()).put("hosts", graphicalHostsSchema());
                break;
            case "inspect_workspace":
                properties.put("workspaceId", stringProperty("Workspace residency ID.")).put("available", booleanProperty("A live shell layout is available."))
                        .put("displayId", integerProperty("Workspace Android display."))
                        .put("coordinateSpace", stringProperty("android_display_pixels."))
                        .put("output", openObjectProperty("Output bounds."))
                        .put("workArea", openObjectProperty("Resolved application work area."))
                        .put("panelArea", openObjectProperty("Resolved panel area."))
                        .put("surfaces", arrayProperty("Native and external shell surfaces.", openObjectProperty("Resolved surface.")))
                        .put("exclusions", arrayProperty("Reserved edge regions, with surfaceId, edge, bounds and affectsWindows.", openObjectProperty("Reservation.")))
                        .put("tasksKnown", booleanProperty("Task state is currently observable; false invalidates retained task state."))
                        .put("tasks", arrayProperty("Managed tasks; consult tasksKnown.", openObjectProperty("Task state.")));
                break;
            case "set_task_state":
                properties.put("accepted", booleanProperty("Intent accepted, not confirmed state."))
                        .put("taskId", integerProperty("Android task ID.")).put("workspaceId", stringProperty("Owning workspace residency."))
                        .put("state", stringProperty("Requested state.")).put("enabled", booleanProperty("Requested value."));
                break;
            case "dialog.show":
            case "notification.post":
            case "interaction.result":
            case "interaction.close":
                properties.put("requestId", stringProperty("Process-local interaction ID."))
                        .put("kind", enumProperty("Interaction kind.", "dialog", "notification"))
                        .put("state", enumProperty("Outcome; pending is not an answer.",
                                "pending", "completed", "cancelled", "expired", "failed", "not_found"))
                        .put("presented", booleanProperty("Dialog resumed or notification submitted to Android; not a guarantee of visibility above other UI."))
                        .put("failure", stringProperty("Failure detail, empty otherwise."))
                        .put("result", objectSchema(new JSONObject()
                                .put("text", stringProperty("Text input or inline notification reply."))
                                .put("confirmed", booleanProperty("True when a confirmation was accepted."))
                                .put("selectedIds", arrayProperty("Selected choice IDs in original order.", stringProperty("Choice ID.")))
                                .put("actionId", stringProperty("Selected notification action ID."))));
                break;
            case "ui.inspect":
                properties.put("backend", stringProperty("atspi for Linux; Android observations retain Android fields."))
                        .put("durationMillis", integerProperty("Linux observation duration, including subscription setup."))
                        .put("truncationReason", stringProperty("Linux traversal limit or early match, empty when not limited; remote failures are in errors."))
                        .put("errors", arrayProperty("Linux D-Bus failures with owner, object and method.", stringProperty("Failure detail.")))
                        .put("sessionId", stringProperty("Linux session identity, when selected."))
                        .put("applicationId", stringProperty("Selected Linux application owner, empty for registered applications."))
                        .put("displayId", nullableIntegerProperty("Observed display; null when a task has no accessible windows or its location is ambiguous."))
                        .put("taskId", nullableIntegerProperty("Requested task id, or null for display scope."))
                        .put("targetAvailable", booleanProperty("At least one window matches the requested scope; its tree may still be unavailable."))
                        .put("unavailableReason", stringProperty("Scope availability/ownership limitation, empty when confirmed."))
                        .put("snapshotId", stringProperty("Short-lived snapshot identity."))
                        .put("complete", booleanProperty("Stable, accessible, complete traversal; separate from text preview truncation."))
                        .put("stable", booleanProperty("Cache invalidated and no accessibility event observed during capture; not a rendering guarantee."))
                        .put("textTruncated", booleanProperty("Preview text was shortened; use ui.read_text."))
                        .put("nodes", arrayProperty("Nodes with opaque handles, parent ids and advertised actions.", openObjectProperty("UI node.")))
                        .put("windows", arrayProperty("Accessibility windows.", openObjectProperty("Window.")));
                break;
            case "ui.wait":
                properties.put("backend", stringProperty("atspi for Linux."))
                        .put("durationMillis", integerProperty("Duration of the final Linux observation, not the full wait."))
                        .put("truncationReason", stringProperty("Linux traversal limit or early match, empty when not limited; remote failures are in errors."))
                        .put("errors", arrayProperty("Linux D-Bus failures with owner, object and method.", stringProperty("Failure detail.")))
                        .put("sessionId", stringProperty("Linux session identity, when selected."))
                        .put("displayId", nullableIntegerProperty("Observed display; null when a task has no accessible windows or its location is ambiguous."))
                        .put("taskId", nullableIntegerProperty("Requested task id, or null for display scope."))
                        .put("targetAvailable", booleanProperty("At least one window matches the requested scope; its tree may still be unavailable."))
                        .put("unavailableReason", stringProperty("Scope availability/ownership limitation, empty when confirmed."))
                        .put("matched", booleanProperty("The requested condition was observed."))
                        .put("timedOut", booleanProperty("Wait ended without observing the condition."))
                        .put("complete", booleanProperty("Completeness of the final observation."))
                        .put("stable", booleanProperty("Final observation had no concurrent accessibility events and its cache was cleared."))
                        .put("matches", arrayProperty("Matching nodes with action handles.", openObjectProperty("UI node.")));
                break;
            case "ui.read_text":
                properties.put("snapshotId", stringProperty("Source snapshot identity."))
                        .put("elementId", stringProperty("Retained element handle."))
                        .put("field", enumProperty("Selected field.", "text", "description"))
                        .put("text", nullableStringProperty("Snapshot text page; null for passwords."))
                        .put("totalLength", nullableIntegerProperty("Full UTF-16 length; null for passwords."))
                        .put("offset", integerProperty("Returned page's UTF-16 start offset."))
                        .put("nextOffset", nullableIntegerProperty("Next page offset, or null when complete/redacted."))
                        .put("redacted", booleanProperty("Password text cannot be returned."));
                break;
            case "device.set_black_screen":
                properties.put("enabled", booleanProperty("Black-screen window policy is applied."))
                        .put("displayId", integerProperty("Phone display, always zero."));
                break;
            case "device.keep_awake":
                properties.put("held", booleanProperty("The wake lock is currently held."))
                        .put("displayId", integerProperty("Display held awake."))
                        .put("leaseId", nullableStringProperty("Token for renewal or release, null after expiry."))
                        .put("remainingMillis", integerProperty("Remaining lease lifetime."))
                        .put("protectedUids", arrayProperty("Application UIDs claimed by virtual-display work.",
                                integerProperty("Android application UID.")))
                        .put("error", stringProperty("Background-protection failure, empty when healthy."));
                break;
            case "get_state":
                properties.put("generatedAtMillis", integerProperty("Timestamp."))
                        .put("app", openObjectProperty("Build identity, process instance and install time."))
                        .put("device", openObjectProperty("Device model and Android release."))
                        .put("readiness", openObjectProperty("Awake/lock state and required prerequisite actions."))
                        .put("connection", openObjectProperty("Listener scope and current granted permissions."))
                        .put("workspaces", arrayProperty("Desktop workspace residencies and their local UI state.", openObjectProperty("Workspace.")))
                        .put("graphics", arrayProperty("Same session catalog as graphics.list.", graphicalSessionSchema()))
                        .put("inputControl", openObjectProperty("Independent input target: requestedDisplayId, readyDisplayId, transitioning, error. keyboardPlacement reports status (inactive, applied, different, unknown, failed) and, for an external target, displayId, requested, observed, observedCode and error. The policy does not indicate keyboard visibility or input readiness."))
                        .put("services", openObjectProperty("Service prerequisites, independent of MCP grants."))
                        .put("limits", openObjectProperty("Active and configured startup limits: maximumAccess (root/shell/app_only), termux, desktop; restartRequired."))
                        .put("runtime", openObjectProperty("Runtime state."));
                break;
            case "get_pointer_state":
                properties.put("generatedAtMillis", integerProperty("Timestamp."))
                        .put("displayId", integerProperty("Display id."))
                        .put("active", booleanProperty(
                                "Whether this is the active desktop display."))
                        .put("provider", stringProperty(
                                "Selected platform pointer provider."))
                        .put("relayRequired", booleanProperty(
                                "Whether this platform requires the mouse relay."))
                        .put("relayReady", booleanProperty(
                                "Whether the required mouse relay is ready."))
                        .put("routingReady", booleanProperty(
                                "Whether input routing is ready."))
                        .put("positionAvailable", booleanProperty(
                                "Whether observed coordinates belong to the requested display."))
                        .put("observation", objectSchema(new JSONObject()
                                .put("displayId", nullableIntegerProperty(
                                        "Observed display, or null when the source cannot identify it."))
                                .put("x", integerProperty("Observed x coordinate."))
                                .put("y", integerProperty("Observed y coordinate.")),
                                "displayId", "x", "y")
                                .put("type", new JSONArray().put("object").put("null"))
                                .put("description", "Raw observation, not necessarily on the requested display."))
                        .put("x", nullableIntegerProperty(
                                "Observed cursor x coordinate."))
                        .put("y", nullableIntegerProperty(
                                "Observed cursor y coordinate."));
                break;
            case "list_displays":
                properties.put("displays", arrayProperty(
                        "Connected displays, including secure output capability and protectedContent source policy.", openObjectProperty("Display.")))
                        .put("presentations", viewerPresentationsProperty())
                        .put("canCreateProtectedDisplay", booleanProperty("Current privileged service has secure-output permission; null if unavailable or unknown.")
                                .put("type", new JSONArray().put("boolean").put("null")))
                        .put("protectedDisplayPermissionError", nullableStringProperty("Protected-display permission query error, if any."))
                        .put("canCreateAlwaysUnlockedDisplay", booleanProperty("Current-service keyguard-exempt display permission; null if unavailable.")
                                .put("type", new JSONArray().put("boolean").put("null")))
                        .put("alwaysUnlockedPermissionError", nullableStringProperty("Always-unlocked permission query error, if any."));
                break;
            case "open_builtin":
                properties.put("accepted", booleanProperty("Launch completed; with an explicit Viewer source, its Surface attached."))
                        .put("displayId", integerProperty("Application destination display."))
                        .put("placement", enumProperty("Resolved task ownership.", "desktop", "display"))
                        .put("presentations", viewerPresentationsProperty());
                break;
            case "select_display_viewer":
                properties.put("viewerId", stringProperty("Selected Viewer binding."))
                        .put("presentations", viewerPresentationsProperty());
                break;
            case "list_tasks":
                properties.put("tasks", arrayProperty(
                                "Task page; graphics links a hosted task to sessionId, protocol, windowId and wholeDesktop, otherwise null.", openObjectProperty("Task.")))
                        .put("count", integerProperty("Returned count."))
                        .put("total", integerProperty("Matching count."))
                        .put("nextCursor", nullableStringProperty(
                                "Next page cursor."));
                break;
            case "list_apps":
                properties.put("apps", arrayProperty(
                                "Application page.", openObjectProperty("App.")))
                        .put("count", integerProperty("Returned count."))
                        .put("total", integerProperty("Matching count."))
                        .put("nextCursor", nullableStringProperty(
                                "Next page cursor."));
                break;
            case "get_app_presentation":
            case "set_app_presentation":
            case "reset_app_presentation":
                properties.put("package", stringProperty(
                                "Android package name."))
                        .put("appIdentity", stringProperty("Profile-scoped application identity."))
                        .put("mode", enumProperty(
                                "Presentation profile mode.",
                                "system", "custom"))
                        .put("scalePercent", nullableIntegerProperty(
                                "Saved custom interface scale."))
                        .put("displays", arrayProperty("Density per active desktop display; empty without Desktop.",
                                objectSchema(new JSONObject()
                                        .put("displayId", integerProperty("Desktop display id."))
                                        .put("displayDensityDpi", integerProperty("Display density."))
                                        .put("expectedDensityDpi", integerProperty("Expected effective task density."))
                                        .put("overrideDensityDpi", integerProperty("Density override; zero inherits.")),
                                        "displayId", "displayDensityDpi", "expectedDensityDpi", "overrideDensityDpi")));
                break;
            case "list_ui_elements":
                properties.put("available", booleanProperty(
                                "Live desktop UI is available."))
                        .put("displayId", integerProperty("Display id."))
                        .put("elements", arrayProperty(
                                "Semantic UI elements.",
                                openObjectProperty("UI element.")))
                        .put("count", integerProperty("Returned count."));
                break;
            case "get_events":
                properties.put("latestId", integerProperty("Latest event id."))
                        .put("events", arrayProperty(
                                "Structured events.", openObjectProperty("Event.")));
                break;
            case "input.pointer_down", "input.pointer_move", "input.pointer_up":
                properties.put("leaseId", stringProperty("Exact pointer hold."))
                        .put("held", booleanProperty("Button remains down."))
                        .put("x", integerProperty("Last position X.")).put("y", integerProperty("Last position Y."))
                        .put("expiresInMillis", integerProperty("Maximum remaining idle time."));
                break;
            case "get_operation":
                properties.put("operationId", stringProperty("Accepted attempt."))
                        .put("instanceId", stringProperty("MagicDesk process retaining this operation."))
                        .put("operation", stringProperty("Command type."))
                        .put("sessionId", stringProperty("Originating graphical or console session."))
                        .put("workingDirectory", stringProperty("Confirmed console directory at command completion."))
                        .put("completed", booleanProperty("Terminal outcome received."))
                        .put("state", enumProperty("Command outcome.", "running", "succeeded", "failed", "cancelled"))
                        .put("elapsedMillis", integerProperty("Time since dispatch until observation or completion."))
                        .put("exitCode", integerProperty("Process exit code, when known."))
                        .put("output", stringProperty("Bounded command output."))
                        .put("outputTruncated", booleanProperty("Receipt retained only a suffix."))
                        .put("error", stringProperty("Transport or cancellation detail, if available."));
                break;
            case "get_diagnostics":
                properties.put("section", stringProperty("Requested diagnostic section."))
                        .put("performance", openObjectProperty("SystemPerformanceHinter availability, live displays and sessions."))
                        .put("transitions", openObjectProperty("WMShell queue state and bounded detail."))
                        .put("services", openObjectProperty("Service capabilities."));
                properties.put("report", stringProperty(
                        "Compatibility report."));
                break;
            case "get_self_test":
                final JSONObject runProperties = new JSONObject();
                selfTestStateProperties(runProperties);
                runProperties.put("buildId", stringProperty("Source build identity."))
                        .put("checks", arrayProperty("Bounded current-run checks.", selfTestCheckSchema()))
                        .put("failures", arrayProperty("Failures within the retained checks.", selfTestCheckSchema()))
                        .put("checksTruncated", booleanProperty("Older checks were evicted."))
                        .put("firstFailure", selfTestCheckSchema()
                                .put("type", new JSONArray().put("object").put("null")));
                properties.put("currentRun", objectSchema(runProperties))
                        .put("lastCompletedResult", openObjectProperty(
                                "Saved result with runId, target, buildId, checks and failures; never attributed to currentRun.")
                                .put("type", new JSONArray().put("object").put("null")));
                break;
            case "wait_for_state":
                properties.put("matched", booleanProperty("The observed condition was satisfied."))
                        .put("waitExpired", booleanProperty("Only this observation wait expired; the operation was not cancelled."))
                        .put("condition", stringProperty("Requested condition."))
                        .put("runKnown", booleanProperty("For self_test_finished: the exact requested run is known."))
                        .put("source", stringProperty("Source of a self-test result: current_run or saved_result."));
                break;
            case "files.upload_begin": case "files.upload_chunk": case "files.upload_status":
            case "files.upload_commit": case "files.upload_abort": case "files.download_begin":
            case "files.download_chunk": case "files.download_finish":
                properties.put("transferId", stringProperty("Transfer identity."))
                        .put("state", stringProperty("active, completed, consumed or aborted."))
                        .put("path", stringProperty("Destination or source path."))
                        .put("size", integerProperty("File bytes."))
                        .put("sha256", stringProperty("Complete file digest."))
                        .put("offset", integerProperty("Acknowledged upload position or requested download offset."))
                        .put("chunkBytes", integerProperty("Maximum decoded chunk bytes."))
                        .put("nextOffset", integerProperty("Next download offset."))
                        .put("data", stringProperty("Base64 download chunk."))
                        .put("eof", booleanProperty("End of download."));
                break;
            case "app.update": case "app.update_status":
                properties.put("updateId", stringProperty("Exact operation id."))
                        .put("previousInstanceId", stringProperty("Process which submitted this installation."))
                        .put("runningApp", openObjectProperty("Current get_state app identity with apkSha256, only for installed update_status receipts."))
                        .put("state", enumProperty("Update outcome. Do not automatically retry an uncertain submission or commit.",
                                "unknown", "submitted", "submission_unknown", "completion_unknown",
                                "installed", "user_action_required", "failed"))
                        .put("sessionId", integerProperty("Android PackageInstaller session id."))
                        .put("sha256", stringProperty("Verified APK digest."))
                        .put("versionCode", integerProperty("Expected installed version code."))
                        .put("versionName", stringProperty("Expected installed version name."))
                        .put("installerStatus", integerProperty("Android PackageInstaller result."))
                        .put("detail", nullableStringProperty("Installer detail."))
                        .put("powerRestore", enumProperty("Power restoration after installation.",
                                "not_requested", "pending", "restored", "failed"))
                        .put("powerRestoreError", nullableStringProperty("Power restoration detail."))
                        .put("runtimeStartError", nullableStringProperty("Failed to restart automation after installation."))
                        .put("receiptError", nullableStringProperty("Invalid worker result; not an installation outcome."));
                break;
            case "run_self_test":
                selfTestStateProperties(properties);
                break;
            case "cancel_self_test":
                selfTestStateProperties(properties);
                properties.put("cancellationStatus", enumProperty(
                        "Cancellation request outcome.",
                        "accepted", "already_requested", "not_active",
                        "run_mismatch", "cleanup_started"));
                break;
            case "capture_screenshot":
                properties.put("frameHash", stringProperty("SHA-256 of returned dimensions and ARGB pixels."))
                        .put("changed", booleanProperty("Different from ifChangedSince."))
                        .put("timedOut", booleanProperty("No change observed before wait expired."))
                        .put("imageIncluded", booleanProperty("PNG included in response."))
                        .put("displayId", integerProperty("Display id."))
                        .put("taskId", integerProperty("Task id, only for task captures."))
                        .put("sourceType", enumProperty("Captured source.", "display", "task", "graphics"))
                        .put("graphicsSessionId", stringProperty("Retained graphics session."))
                        .put("windowId", integerProperty("Native output window."))
                        .put("frameSequence", integerProperty("Received output frame sequence."))
                        .put("frameUptimeMillis", integerProperty("Monotonic frame receipt time."))
                        .put("sourceWidth", integerProperty("Full source-image width before region crop."))
                        .put("sourceHeight", integerProperty("Full source-image height before region crop."))
                        .put("taskWidth", integerProperty("Original task width; Android may scale the captured image."))
                        .put("taskHeight", integerProperty("Original task height; Android may scale the captured image."))
                        .put("topActivity", stringProperty("Top Activity recorded in the task capture."))
                        .put("width", integerProperty("Image width."))
                        .put("height", integerProperty("Image height."))
                        .put("displayWidth", integerProperty("Full display width in pixels."))
                        .put("displayHeight", integerProperty("Full display height in pixels."))
                        .put("rotation", integerProperty("Android Surface rotation: 0, 1, 2 or 3."))
                        .put("sourceBounds", objectSchema(new JSONObject()
                                .put("left", integerProperty("Image origin x within the source image."))
                                .put("top", integerProperty("Image origin y within the source image."))
                                .put("right", integerProperty("Exclusive right edge."))
                                .put("bottom", integerProperty("Exclusive bottom edge.")), "left", "top", "right", "bottom"))
                        .put("mimeType", stringProperty("Image MIME type."))
                        .put("captureSource", stringProperty("Capture source."));
                break;
            case "sample_pixels":
                properties.put("displayId", integerProperty("Display id."))
                        .put("samples", arrayProperty(
                                "Pixel values.", openObjectProperty("Pixel.")));
                break;
            case "get_recording_status":
            case "start_recording":
            case "stop_recording":
                properties.put("state", stringProperty("Recording state."))
                        .put("message", stringProperty("Recording detail."));
                break;
            case "list_app_actions":
                properties.put("package", stringProperty("Package."))
                        .put("appIdentity", stringProperty("Profile-scoped application identity."))
                        .put("actions", arrayProperty(
                                "Available actions.",
                                openObjectProperty("Application action.")));
                break;
            case "query_intent_handlers":
                properties.put("kind", stringProperty("Component kind."))
                        .put("visibilityScope", stringProperty(
                                "Package visibility identity used by discovery."))
                        .put("count", integerProperty("Returned handler count."))
                        .put("truncated", booleanProperty(
                                "Whether more handlers were available."))
                        .put("handlers", arrayProperty(
                                "Resolved Android handlers.",
                                openObjectProperty("Handler.")));
                break;
            case "launch_app":
                properties.put("package", stringProperty("Target package."))
                        .put("appIdentity", stringProperty("Profile-scoped application identity."));
                taskLaunchResultProperties(properties);
                break;
            case "launch_intent":
            case "open_uri":
            case "open_file":
            case "share":
                activityLaunchResultProperties(properties);
                break;
            case "list_android_actions":
                properties.put("actions", arrayProperty(
                        "Stable semantic Android actions.",
                        openObjectProperty("Android action.")));
                break;
            case "invoke_android_action":
                activityLaunchResultProperties(properties);
                break;
            case "get_activity_history":
                properties.put("launches", arrayProperty(
                        "Bounded observed Activity launch history.",
                        openObjectProperty("Activity launch evidence.")));
                break;
            case "invoke_app_action":
                properties.put("package", stringProperty("Package."))
                        .put("actionId", stringProperty("Application action id."))
                        .put("instance", stringProperty(
                                "Requested task instance policy."));
                taskLaunchResultProperties(properties);
                break;
            case "list_notifications":
                properties.put("connected", booleanProperty(
                                "Notification listener connection state."))
                        .put("connectionIssue", stringProperty(
                                "Connection diagnostic code."))
                        .put("unreadCount", integerProperty(
                                "Active unread notification count."))
                        .put("notifications", arrayProperty(
                                "Active notifications.",
                                openObjectProperty("Notification.")));
                break;
            case "invoke_notification":
                properties.put("key", stringProperty(
                                "Opaque notification key."))
                        .put("operation", stringProperty(
                                "Accepted notification operation."));
                break;
            case "get_intent_result":
                properties.put("requestId", stringProperty(
                                "Activity result request id."))
                        .put("state", stringProperty(
                                "pending, completed, failed, or not_found."))
                        .put("timestampMillis", integerProperty(
                                "Last result-state timestamp."))
                        .put("resultCode", integerProperty(
                                "Android Activity result code when completed."))
                        .put("consumed", booleanProperty(
                                "Whether this read removed the terminal result."))
                        .put("releasedPersistedUris", arrayProperty(
                                "Persisted URI grants released by consume=true.",
                                stringProperty("Released content URI.")))
                        .put("data", openObjectProperty(
                                "Sanitized result Intent data."));
                break;
            case "search_app_functions":
                properties.put("count", integerProperty(
                                "Returned App Function count."))
                        .put("truncated", booleanProperty(
                                "Whether more functions were available."))
                        .put("functions", arrayProperty(
                                "Discovered App Functions.",
                                openObjectProperty("App Function.")));
                break;
            case "execute_app_function":
                properties.put("package", stringProperty("Target package."))
                        .put("functionId", stringProperty("Function id."))
                        .put("result", openObjectProperty(
                                "Returned GenericDocument."));
                break;
            case "clipboard.read_text":
            case "clipboard.write_text":
            case "clipboard.clear":
                properties.put("access", stringProperty(
                                "Android clipboard access state."))
                        .put("itemCount", integerProperty(
                                "Clipboard item count, or -1 for metadata-only state."))
                        .put("mimeTypes", arrayProperty(
                                "Declared clipboard MIME types.",
                                stringProperty("MIME type.")))
                        .put("sensitive", booleanProperty(
                                "Whether the clipboard is marked sensitive."))
                        .put("magicDeskFileClip", booleanProperty(
                                "Whether this is a MagicDesk file-operation clip."))
                        .put("textLength", integerProperty(
                                "Text length when text was read or written."));
                if ("clipboard.read_text".equals(toolName)) {
                    properties.put("matched", booleanProperty("Present with expectedText; false means the observation deadline expired."));
                    properties.put("text", stringProperty(
                                    "Bounded clipboard text returned by the explicit read."))
                            .put("truncated", booleanProperty(
                                    "Whether clipboard text exceeded the returned limit."));
                }
                break;
            case "clipboard.open":
            case "clipboard.share":
                activityLaunchResultProperties(properties);
                break;
            case "send_broadcast":
            case "start_service":
                properties.put("kind", stringProperty("Component kind."))
                        .put("action", stringProperty("Intent action."))
                        .put("component", stringProperty("Target component."));
                break;
            case "launch_desktop_entry":
                properties.put("kind", stringProperty("Desktop entry kind."))
                        .put("displayId", integerProperty("Display id."))
                        .put("accepted", booleanProperty("Launch was accepted; observe readiness separately."))
                        .put("source", stringProperty("File authority."))
                        .put("desktopPath", stringProperty("Desktop file path."))
                        .put("placement", stringProperty("Resolved placement."));
                break;
            case "list_desktop_entries":
                properties.put("entries", arrayProperty("Installed applications.", objectSchema(new JSONObject()
                                .put("name", stringProperty("Application name."))
                                .put("source", stringProperty("File authority for launch_desktop_entry."))
                                .put("desktopPath", stringProperty("Desktop file path for launch_desktop_entry."))
                                .put("backend", stringProperty("Execution backend."))
                                .put("terminal", booleanProperty("Launches a terminal."))
                                .put("graphics", objectSchema(new JSONObject()
                                        .put("protocol", enumProperty("Graphical protocol.", "x11", "wayland"))
                                        .put("mode", enumProperty("Graphical presentation.", "application", "desktop")), "protocol", "mode")
                                        .put("type", new JSONArray().put("object").put("null"))))))
                        .put("source", stringProperty("Catalog source."))
                        .put("total", integerProperty("Matching application count."))
                        .put("truncated", booleanProperty("More entries matched than returned."));
                break;
            case "begin_trace":
                properties.put("traceId", stringProperty("Trace id."))
                        .put("startedAtMillis", integerProperty(
                                "Trace start timestamp."))
                        .put("afterEventId", integerProperty(
                                "Event sequence baseline."));
                break;
            case "end_trace":
                properties.put("traceId", stringProperty("Trace id."))
                        .put("truncated", booleanProperty(
                                "Older trace events were evicted."))
                        .put("eventCount", integerProperty(
                                "Returned event count."))
                        .put("failureCount", integerProperty(
                                "Returned failure count."))
                        .put("events", arrayProperty(
                                "Events recorded during the trace.",
                                openObjectProperty("Event.")))
                        .put("failures", arrayProperty(
                                "Failed operations, crashes, and ANRs.",
                                openObjectProperty("Failure event.")))
                        .put("state", openObjectProperty(
                                "Final desktop state."))
                        .put("tasks", openObjectProperty(
                                "Final task snapshot."));
                break;
            case "files.list":
                properties.put("path", stringProperty("Directory path."))
                        .put("entries", arrayProperty(
                                "File entries.", openObjectProperty("File.")))
                        .put("nextCursor", nullableStringProperty(
                                "Next page cursor."));
                break;
            case "files.stat":
            case "files.create":
            case "files.rename":
                properties.put("file", openObjectProperty("File metadata."));
                break;
            case "console.open":
            case "console.status":
            case "console.cancel":
            case "console.close":
                properties.put("sessionId", stringProperty("Session id."))
                        .put("linuxSessionId", nullableStringProperty("Captured Linux session, null for Android."))
                        .put("backend", nullableStringProperty("Host executor: app, shell or termux; null for a connected Linux session."))
                        .put("executorUid", nullableIntegerProperty("Host executor UID; null for a connected Linux session."))
                        .put("busy", booleanProperty("A command owns this console."))
                        .put("activeOperationId", stringProperty("Current background command receipt, if any."))
                        .put("available", booleanProperty("Captured execution context remains available."))
                        .put("workingDirectory", stringProperty(
                                "Current directory."));
                break;
            case "console.execute":
                properties.put("sessionId", stringProperty("Session id."))
                        .put("operationId", stringProperty("Background command receipt for get_operation."))
                        .put("accepted", booleanProperty("Background command was accepted, not necessarily completed."))
                        .put("exitCode", integerProperty("Command exit code."))
                        .put("output", stringProperty("Combined output."))
                        .put("stderr", stringProperty("Diagnostics when stdout is redirected."))
                        .put("stderrTruncated", booleanProperty("Whether diagnostics exceeded the capture limit."))
                        .put("stdoutDelivery", objectSchema(new JSONObject()
                                .put("completed", booleanProperty("PTY accepted all encoded bytes; not a rendering acknowledgement."))
                                .put("sourceBytes", integerProperty("Raw stdout bytes received."))
                                .put("bytesWritten", integerProperty("Confirmed PTY bytes, including presentation framing."))
                                .put("writeUnconfirmed", booleanProperty("A write may have occurred without acknowledgement; do not replay."))
                                .put("errno", integerProperty("Last reported native delivery errno."))))
                        .put("workingDirectory", stringProperty(
                                "Current directory."));
                break;
            case "terminal.open":
                properties.put("accepted", booleanProperty(
                                "Whether the launch was accepted."))
                        .put("terminalId", stringProperty(
                                "Reserved interactive terminal id."))
                        .put("backend", stringProperty(
                                "Selected terminal backend."))
                        .put("observed", booleanProperty(
                                "Whether the terminal registered before the response."))
                        .put("workingDirectory", stringProperty(
                                "Requested initial directory."))
                        .put("commandProvided", booleanProperty(
                                "Whether an initial command was supplied."));
                break;
            case "terminal.attach":
                properties.put("terminalId", stringProperty("Attached terminal session."))
                        .put("observed", booleanProperty("An attached terminal window was observed."));
                break;
            case "terminal.list":
                properties.put("count", integerProperty(
                                "Number of live terminal windows."))
                        .put("terminals", arrayProperty(
                                "Live terminal windows.",
                                openObjectProperty("Terminal.")));
                break;
            case "terminal.status":
                terminalResultProperties(properties);
                break;
            case "terminal.read":
                properties.put("terminalId", stringProperty(
                                "Interactive terminal id."))
                        .put("scope", stringProperty("Returned text region."))
                        .put("available", booleanProperty("Whether the requested output remains available."))
                        .put("commandId", nullableIntegerProperty("Command id, or null outside command scope."))
                        .put("text", stringProperty("Terminal text."))
                        .put("truncated", booleanProperty(
                                "Whether older text was omitted."));
                break;
            case "terminal.write":
                properties.put("terminalId", stringProperty(
                                "Interactive terminal id."))
                        .put("characters", integerProperty(
                                "Number of accepted characters."));
                break;
            case "terminal.emit":
            case "tmux.emit":
                properties.put(toolName.equals("terminal.emit") ? "terminalId" : "target",
                                stringProperty("Resolved output target."))
                        .put("bytesRequested", integerProperty("Requested output bytes."))
                        .put("bytesWritten", integerProperty("Bytes written to the slave PTY, not a rendering acknowledgement."))
                        .put("errno", integerProperty("Native write error; zero on success."));
                break;
            case "tmux.panes":
                properties.put("count", integerProperty("Number of live writable panes."))
                        .put("panes", arrayProperty("Pane identities and opaque output targets.", openObjectProperty("tmux pane.")));
                break;
            case "terminal.send_key":
                properties.put("terminalId", stringProperty(
                                "Interactive terminal id."))
                        .put("keyCode", integerProperty(
                                "Resolved Android key code."))
                        .put("metaState", integerProperty(
                                "Resolved Android modifier state."));
                break;
            case "terminal.close":
                properties.put("terminalId", stringProperty(
                        "Interactive terminal id."));
                break;
            case "terminal.detach":
                properties.put("terminalId", stringProperty("Interactive terminal id."))
                        .put("ptyRetained", booleanProperty("False for a disconnected tmux client; its tmux session remains."));
                break;
            case "tmux.list":
                properties.put("available", booleanProperty(
                                "Whether tmux is installed inside Termux."))
                        .put("detail", stringProperty(
                                "Availability detail when tmux is absent."))
                        .put("count", integerProperty(
                                "Number of persistent tmux sessions."))
                        .put("sessions", arrayProperty(
                                "Persistent tmux sessions.",
                                openObjectProperty("tmux session.")));
                break;
            case "tmux.open":
                properties.put("accepted", booleanProperty(
                                "Whether the terminal launch was accepted."))
                        .put("terminalId", stringProperty(
                                "Reserved interactive terminal id."))
                        .put("observed", booleanProperty(
                                "Whether the terminal registered before the response."))
                        .put("tmuxSessionId", stringProperty(
                                "Resolved tmux session id, including newly created sessions."))
                        .put("tmuxSessionName", stringProperty(
                                "Requested tmux session name."));
                break;
            default:
                properties.put("accepted", booleanProperty(
                        "Operation was accepted when present."));
                break;
        }
        if (AutomationFollowUp.supported(toolName)) properties.put("followUp", objectSchema(new JSONObject()
                .put("kind", enumProperty("Operation result or independently observed state.", "result", "state"))
                .put("tool", stringProperty("Next read command; its own permission applies."))
                .put("arguments", openObjectProperty("Exact observation arguments.")), "kind", "tool", "arguments"));
        return new JSONObject()
                .put("type", "object")
                .put("title", toolName + " data")
                .put("properties", properties)
                .put("additionalProperties", true);
    }

    private static JSONObject viewerPresentationsProperty() throws JSONException {
        return arrayProperty("Live Viewer bindings; a nonnegative taskId identifies a window for close_task.",
                objectSchema(new JSONObject()
                        .put("id", stringProperty("Binding identity for select_display_viewer."))
                        .put("taskId", integerProperty("Android Viewer task, or -1 if no Activity hosts the output."))
                        .put("windowHost", enumProperty("Android window hosting the surface.", "activity", "presentation"))
                        .put("sourceDisplayId", integerProperty("Source logical display."))
                        .put("sourceUniqueId", stringProperty("Exact source identity."))
                        .put("outputDisplayId", integerProperty("Display containing the Viewer window."))
                        .put("outputUniqueId", stringProperty("Exact output identity."))
                        .put("mode", enumProperty("Viewer mode, matching the launch option.", "output", "mirror"))
                        .put("transport", enumProperty("Actual presentation mechanism.", "direct", "mirror"))
                        .put("ready", booleanProperty("Surface attached, not proof of the first rendered frame."))
                        .put("immersive", booleanProperty("Viewer controls hidden and immersive bars requested."))
                        .put("protectedContent", booleanProperty("Protected source policy."))
                        .put("error", stringProperty("Last binding failure, empty otherwise."))));
    }

    private static void activityLaunchResultProperties(
            final JSONObject properties) throws JSONException {
        properties.put("kind", stringProperty(
                        "Android component kind."))
                .put("action", stringProperty("Android Intent action."))
                .put("dataUri", stringProperty("Android Intent data URI."))
                .put("mimeType", stringProperty("Android Intent MIME type."))
                .put("package", stringProperty("Requested target package."))
                .put("component", stringProperty(
                        "Requested target component."))
                .put("resolvedComponent", stringProperty(
                        "Resolved target Activity."))
                .put("resolution", enumProperty(
                        "Activity resolution state.",
                        "concrete", "resolver", "none"))
                .put("handlerCount", integerProperty(
                        "Number of matching Activity handlers."))
                .put("authorization", openObjectProperty(
                        "App-identity Activity authorization decision."))
                .put("launchIdentity", enumProperty(
                        "Identity authorized to initiate the Activity.",
                        "application", "shell"))
                .put("delivery", enumProperty(
                        "Activity delivery mechanism.",
                        "direct-intent",
                        "pending-intent",
                        "activity-result-relay"))
                .put("relay", booleanProperty(
                        "Whether an Activity-result relay owns the launch."))
                .put("resultExpected", booleanProperty(
                        "Whether an Activity result is pending."))
                .put("requestId", stringProperty(
                        "Optional Activity result request id."));
        taskLaunchResultProperties(properties);
    }

    private static void taskLaunchResultProperties(
            final JSONObject properties) throws JSONException {
        properties.put("displayId", integerProperty("Display id."))
                .put("placement", enumProperty("Resolved placement.", "display", "desktop"))
                .put("accepted", booleanProperty("Android accepted dispatch; not proof that a window appeared."))
                .put("nextAction", stringProperty("Required observation after an ordinary launch."))
                .put("mode", stringProperty("Requested launch mode."))
                .put("taskObserved", booleanProperty(
                        "Whether the production launch identified a task."))
                .put("taskId", integerProperty("Observed final task id."))
                .put("transportTaskId", integerProperty(
                        "Task id first identified by the launch transport."))
                .put("reused", booleanProperty(
                        "Whether an existing task was reused."))
                .put("observedComponent", stringProperty(
                        "Observed root Activity component."))
                .put("observedTopActivity", stringProperty(
                        "Observed top Activity component."))
                .put("observedActivityType", integerProperty(
                        "Observed Android activity type."))
                .put("observedMode", stringProperty(
                        "Observed semantic windowing mode."))
                .put("nativeWindowingMode", stringProperty(
                        "Observed framework windowing mode."))
                .put("bounds", openObjectProperty(
                        "Observed task bounds."));
    }

    private static void selfTestStateProperties(
            final JSONObject properties) throws JSONException {
        properties.put("runId", nullableIntegerProperty(
                        "Current or most recently completed run id."))
                .put("state", enumProperty(
                        "Self-test lifecycle state.",
                        "idle", "starting", "running", "cleanup",
                        "completed", "cancelled"))
                .put("active", booleanProperty(
                        "Whether the run is starting, running, or cleaning up."))
                .put("target", nullableStringProperty(
                        "Selected phone, simulated, wired, or wireless target."))
                .put("engine", nullableStringProperty("Selected system or magicdesk window owner."))
                .put("mode", nullableStringProperty(
                        "Selected full or fail_fast execution mode."))
                .put("stage", nullableStringProperty(
                        "Existing code of the currently executing stage."))
                .put("lastCompletedStage", nullableStringProperty(
                        "Existing code of the last result-recorded stage."))
                .put("progress", objectSchema(new JSONObject()
                        .put("stageLabel", stringProperty("Current check label, when available."))
                        .put("lastLabel", stringProperty("Last completed check label."))
                        .put("lastResult", stringProperty("Last check result, or empty before a check."))
                        .put("lastDetail", stringProperty("Bounded last check detail."))
                        .put("passed", integerProperty("Completed PASS count."))
                        .put("warnings", integerProperty("Completed WARN count."))
                        .put("failed", integerProperty("Completed FAIL count."))
                        .put("notTested", integerProperty("Completed NOT_TESTED count."))))
                .put("cancelRequested", booleanProperty(
                        "Whether cancellation has been requested."))
                .put("cancellationReason", nullableStringProperty("user or session_closed, otherwise null."))
                .put("outcome", enumProperty("Run outcome, independent of wait expiration.",
                        "none", "pending", "passed", "warnings", "failed", "cancelled"))
                .put("requestedAtMillis", nullableIntegerProperty(
                        "Request timestamp."))
                .put("startedAtMillis", nullableIntegerProperty(
                        "Execution start timestamp."))
                .put("completedAtMillis", nullableIntegerProperty(
                        "Terminal-state timestamp."))
                .put("detail", stringProperty("Lifecycle detail."));
    }

    private static JSONObject selfTestCheckSchema() throws JSONException {
        return objectSchema(new JSONObject()
                .put("code", stringProperty("Existing self-test check code."))
                .put("state", enumProperty("Check result.", "PASS", "WARN", "FAIL", "NOT_TESTED"))
                .put("label", stringProperty("Check label."))
                .put("detail", stringProperty("Bounded check detail.")));
    }

    private static void terminalResultProperties(
            final JSONObject properties) throws JSONException {
        properties.put("terminalId", stringProperty(
                        "Interactive terminal id."))
                .put("taskId", integerProperty("Android task id."))
                .put("displayId", integerProperty("Android display id."))
                .put("focused", booleanProperty("Window focus state."))
                .put("ready", booleanProperty("PTY readiness."))
                .put("processId", integerProperty("Interactive shell PID."))
                .put("columns", integerProperty("Terminal columns."))
                .put("rows", integerProperty("Terminal rows."))
                .put("workingDirectory", stringProperty(
                        "Current shell directory."))
                .put("title", stringProperty("Terminal OSC title."))
                .put("taskLabel", stringProperty(
                        "Current label derived from process metadata and OSC title."))
                .put("foregroundProcess", openObjectProperty(
                        "Foreground PTY process metadata."))
                .put("semantics", openObjectProperty("Status-only OSC metadata: shellState, up to 128 commands, progress, last notification and up to 256 visible-screen link spans. Positions are zero-based buffer cells; negative rows are scrollback; endColumn is exclusive. Unknown exit codes are null."));
    }

    private static JSONObject appearanceSchema(JSONObject properties, String... required) throws JSONException {
        return objectSchema(properties.put("workspaceKey", stringProperty(
                "Stable workspace/profile identity, never a transient displayId or workspace residency ID. Omit for global defaults.")), required);
    }

    private static JSONObject emptySchema() throws JSONException {
        return objectSchema(new JSONObject());
    }

    private static JSONObject objectSchema(
            final JSONObject properties,
            final String... required) throws JSONException {
        final JSONObject schema = new JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("additionalProperties", false);
        if (required != null && required.length > 0) {
            final JSONArray names = new JSONArray();
            for (final String name : required) {
                names.put(name);
            }
            schema.put("required", names);
        }
        return schema;
    }

    private static JSONObject requiredOnly(final String... properties)
            throws JSONException {
        return new JSONObject().put(
                "required", new JSONArray(java.util.List.of(properties)));
    }

    private static JSONArray eitherField(String first, String second) throws JSONException {
        return new JSONArray().put(requiredOnly(first)).put(requiredOnly(second));
    }

    private static JSONObject stringProperty(final String description)
            throws JSONException {
        return new JSONObject()
                .put("type", "string")
                .put("description", description);
    }

    private static JSONObject integerProperty(final String description)
            throws JSONException {
        return new JSONObject()
                .put("type", "integer")
                .put("description", description);
    }

    private static JSONObject integerRangeProperty(
            final String description,
            final int minimum,
            final int maximum) throws JSONException {
        return integerProperty(description)
                .put("minimum", minimum)
                .put("maximum", maximum);
    }

    private static JSONObject booleanProperty(final String description)
            throws JSONException {
        return new JSONObject()
                .put("type", "boolean")
                .put("description", description);
    }

    private static JSONObject nullableStringProperty(
            final String description) throws JSONException {
        return new JSONObject()
                .put("type", new JSONArray().put("string").put("null"))
                .put("description", description);
    }

    private static JSONObject nullableIntegerProperty(
            final String description) throws JSONException {
        return new JSONObject()
                .put("type", new JSONArray().put("integer").put("null"))
                .put("description", description);
    }

    private static JSONObject openObjectProperty(final String description)
            throws JSONException {
        return new JSONObject()
                .put("type", "object")
                .put("description", description)
                .put("additionalProperties", true);
    }

    private static JSONObject arrayProperty(
            final String description,
            final JSONObject items) throws JSONException {
        return new JSONObject()
                .put("type", "array")
                .put("description", description)
                .put("items", items);
    }

    private static JSONObject enumProperty(
            final String description,
            final String... values) throws JSONException {
        final JSONArray choices = new JSONArray();
        for (final String value : values) {
            choices.put(value);
        }
        return stringProperty(description).put("enum", choices);
    }

    private static JSONObject boundsProperty(final String description)
            throws JSONException {
        return objectSchema(new JSONObject()
                        .put("left", integerProperty("Left coordinate."))
                        .put("top", integerProperty("Top coordinate."))
                        .put("right", integerProperty("Right coordinate."))
                        .put("bottom", integerProperty("Bottom coordinate.")),
                "left", "top", "right", "bottom")
                .put("description", description);
    }
}
