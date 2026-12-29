package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Process;
import android.util.DisplayMetrics;
import android.view.Display;
import android.hardware.display.DisplayManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Reads structured desktop state without mutating the active session. */
final class DesktopAutomationStateReader {
    private final Context mContext;

    DesktopAutomationStateReader(final Context context) {
        if (context == null) {
            throw new IllegalArgumentException("context is required");
        }
        mContext = context.getApplicationContext();
    }

    private JSONObject integrationPackages() throws JSONException {
        final JSONObject result = new JSONObject();
        for (final IntegrationPackage integration : IntegrationPackage.values()) {
            final String configured = integration.configured(mContext);
            result.put(integration.key, new JSONObject().put("active", integration.selected())
                    .put("configured", configured)
                    .put("restartRequired", integration.restartRequired(mContext)));
        }
        return result;
    }

    JSONObject state() throws JSONException {
        final ShellAccess.Snapshot shell = ShellAccess.currentSnapshot();
        final TermuxIntegration.Endpoint termux = TermuxIntegration.inspect(mContext);
        final PlatformDriver platform = PlatformDrivers.current();
        final JSONArray workspaces = new JSONArray();
        for (final DesktopSessionSnapshot session : DesktopRuntimeBridge.getWorkspaces()) {
            final DesktopDisplayTarget target = session.target();
            if (target == null) { continue; }
            workspaces.put(sessionJson(session, target).put("engine", "system"));
        }
        for (var workspace : BuiltInWindowRegistry.composedWorkspaces()) {
            int id = workspace.output.id;
            var viewer = DisplayPresentations.forSource(id);
            var ui = DesktopRuntimeBridge.getAutomationUiSnapshot(id);
            workspaces.put(new JSONObject().put("id", workspace.id).put("displayId", id).put("engine", "magicdesk")
                    .put("outputDisplayId", viewer == null ? id : viewer.output.id)
                    .put("hostTaskId", workspace.host.getTaskId()).put("active", true).put("starting", false)
                    .put("controlsInput", id == MagicDeskRuntime.inputDisplayId()).put("ui", uiJson(ui))
                    .put("desktopWindowFocused", DesktopRuntimeBridge.isDesktopWindowFocused(id))
                    .put("taskbarVisible", ui.available ? ui.taskbarVisible : JSONObject.NULL));
        }
        final int inputDisplayId = MagicDeskRuntime.inputDisplayId();
        final DesktopWindowObservation windows =
                DesktopWindowObservation.capture();
        final JSONObject result = new JSONObject()
                .put("generatedAtMillis", System.currentTimeMillis())
                .put("app", AutomationDeviceState.appJson(mContext))
                .put("device", AutomationDeviceState.deviceJson())
                .put("services", RuntimeCapabilities.current(shell, termux).toJson())
                .put("limits", RuntimeLimits.toJson(mContext))
                .put("inputControl", new JSONObject()
                        .put("requestedDisplayId", inputDisplayId)
                        .put("readyDisplayId", MagicDeskRuntime.readyInputDisplayId())
                        .put("transitioning", MagicDeskRuntime.inputTransitioning())
                        .put("error", MagicDeskRuntime.inputError())
                        .put("keyboardPlacement", keyboardPlacementJson(MagicDeskRuntime.inputKeyboardPlacement())))
                .put("readiness", AutomationDeviceState.capture(mContext)
                        .toJson(shell.isReady()))
                .put("shell", new JSONObject()
                        .put("backend", shell.backend.name().toLowerCase(java.util.Locale.ROOT))
                        .put("configuredBackend", ShellBackend.configured(mContext).name().toLowerCase(java.util.Locale.ROOT))
                        .put("enabled", RuntimeLimits.active().privilegedAllowed())
                        .put("restartRequired", RuntimeLimits.restartRequired(mContext))
                        .put("access", shell.accessLabel())
                        .put("managerPackage", shell.backend == ShellBackend.SHIZUKU
                                ? IntegrationPackage.SHIZUKU.selected() : JSONObject.NULL)
                        .put("ready", shell.isReady())
                        .put("installed", RuntimeLimits.active().privilegedAllowed() ? shell.installed : JSONObject.NULL)
                        .put("running", shell.running)
                        .put("permissionGranted", shell.permissionGranted)
                        .put("uid", shell.uid)
                        .put("apiVersion", shell.version < 0 ? JSONObject.NULL : shell.version)
                        .put("error", shell.error))
                .put("termux", termux.toJson())
                .put("graphics", AutomationGraphics.snapshot())
                .put("integrationPackages", integrationPackages())
                .put("platform", new JSONObject()
                        .put("id", platform.id())
                        .put("name", platform.name())
                        .put("selection", PlatformDrivers.selectionDetail()))
                .put("workspaces", workspaces)
                .put("homeLease", homeLeaseJson())
                .put("runtime", new JSONObject()
                        .put("mouseBridgeReady",
                                MagicDeskRuntime.isPointerTransportReady(inputDisplayId))
                        .put("touchpadVisible",
                                DesktopOperations.isTouchpadVisible())
                        .put("controlPanelVisible",
                                ControlActivity.isControlPanelVisible())
                        .put("blackScreenEnabled",
                                AutomationMainThread.read(ControlActivity::blackScreenEnabled))
                        .put("wakeLockHeld",
                                MagicDeskRuntime.isSessionWakeLockHeld())
                        .put("selfTestRunning",
                                DesktopSelfTestController.isRunning())
                        .put("terminalWindows",
                                ConsoleTerminalRegistry.windowCount())
                        .put("terminalSessions", ConsoleTerminalRegistry.registeredCount())
                        .put("graphicalSessions", GraphicalSessions.count()))
                .put("windows", windows.toJson())
                .put("mcp", MagicDeskMcpRuntime.snapshotJson())
                .put("eventSequence",
                        DesktopAutomationEventJournal.latestId());
        return result;
    }

    JSONObject pointerState(final JSONObject arguments) throws JSONException {
        final Integer requestedDisplayId = optionalInteger(
                arguments == null ? new JSONObject() : arguments,
                "displayId");
        final int controlledDisplay = MagicDeskRuntime.inputDisplayId();
        final int displayId = requestedDisplayId == null ? controlledDisplay : requestedDisplayId;
        final PlatformSelection.Provider provider = PlatformDrivers.current()
                .selection().provider(PlatformComponent.POINTER);
        final DesktopPointerState state = displayId >= Display.DEFAULT_DISPLAY
                ? MagicDeskRuntime.getPointerState(displayId) : null;
        final PointerPosition position = state == null ? null : state.positionOnDisplay();
        final PointerPosition observation = state == null ? null : state.observation;
        return new JSONObject()
                .put("generatedAtMillis", System.currentTimeMillis())
                .put("displayId", displayId)
                .put("active", displayId >= 0 && displayId == controlledDisplay)
                .put("provider", state != null
                        ? state.provider
                        : provider == null ? "android" : provider.id)
                .put("relayRequired", state != null
                        && state.relayRequired)
                .put("relayReady", state != null
                        && state.relayReady)
                .put("routingReady", state != null
                        && state.routingReady)
                .put("positionAvailable", position != null)
                .put("observation", observation == null ? JSONObject.NULL
                        : new JSONObject()
                                .put("displayId", observation.displayId < 0
                                        ? JSONObject.NULL : observation.displayId)
                                .put("x", observation.x)
                                .put("y", observation.y))
                .put("x", position == null ? JSONObject.NULL : position.x)
                .put("y", position == null ? JSONObject.NULL : position.y);
    }

    static JSONObject keyboardPlacementJson(KeyboardPlacement placement) throws JSONException {
        JSONObject json = new JSONObject().put("status", placement.status().name().toLowerCase(Locale.ROOT));
        if (placement.status() == KeyboardPlacement.Status.INACTIVE) return json;
        return json.put("displayId", placement.displayId())
                .put("requested", placement.requested().name().toLowerCase(Locale.ROOT))
                .put("observed", placement.observed().name().toLowerCase(Locale.ROOT))
                .put("observedCode", placement.observedCode() == null ? JSONObject.NULL : placement.observedCode())
                .put("error", placement.error());
    }

    private static JSONObject uiJson(final DesktopUiSnapshot ui)
            throws JSONException {
        final JSONArray panels = new JSONArray();
        for (DesktopUiSnapshot.Panel panel : ui.panels) {
            panels.put(new JSONObject()
                    .put("id", panel.id())
                    .put("visible", panel.visible())
                    .put("edge", panel.edge().name().toLowerCase(Locale.ROOT))
                    .put("bounds", rectJson(panel.bounds()))
                    .put("paintBounds", rectJson(panel.paintBounds()))
                    .put("outputBounds", rectJson(panel.outputBounds())));
        }
        return new JSONObject()
                .put("available", ui.available)
                .put("displayId", ui.displayId)
                .put("taskbar", new JSONObject()
                        .put("visible", ui.taskbarVisible)
                        .put("bounds", rectJson(ui.taskbarBounds)))
                .put("panels", panels)
                .put("startVisible", ui.startVisible)
                .put("popup", new JSONObject()
                        .put("visible", ui.popupVisible)
                        .put("title", ui.popupTitle)
                        .put("bounds", rectJson(ui.popupBounds)))
                .put("wallpaper", new JSONObject()
                        .put("rendered", ui.wallpaperRendered)
                        .put("fallback", ui.fallbackWallpaper));
    }

    JSONObject displays() throws JSONException {
        final JSONArray displays = new JSONArray();
        final DisplayManager manager =
                mContext.getSystemService(DisplayManager.class);
        String catalogError = null;
        Boolean protectedPermission = null;
        String protectedPermissionError = null;
        Boolean unlockedPermission = null;
        String unlockedPermissionError = null;
        DesktopDisplayInfo[] catalog = new DesktopDisplayInfo[0];
        try { catalog = DesktopDisplayCatalog.read(); }
        catch (java.io.IOException | RuntimeException error) { catalogError = error.getMessage(); }
        if (ShellAccess.isReady()) {
            try { protectedPermission = ShellAccess.canCreateProtectedDisplay(); }
            catch (java.io.IOException error) { protectedPermissionError = error.getMessage(); }
            try { unlockedPermission = ShellAccess.canCreateAlwaysUnlockedDisplay(); }
            catch (java.io.IOException error) { unlockedPermissionError = error.getMessage(); }
        }
        if (manager != null) {
            for (final Display display : manager.getDisplays()) {
                final JSONObject item = displayJson(display);
                for (final DesktopDisplayInfo info : catalog) {
                    if (info.id == display.getDisplayId()) {
                        final JSONObject metadata = DesktopDisplayCatalog.json(info);
                        for (final java.util.Iterator<String> keys = metadata.keys(); keys.hasNext();) {
                            final String key = keys.next();
                            item.put(key, metadata.get(key));
                        }
                    }
                }
                displays.put(item);
            }
        }
        return new JSONObject()
                .put("generatedAtMillis", System.currentTimeMillis())
                .put("displays", displays)
                .put("presentations", DisplayPresentations.snapshot())
                .put("canCreateProtectedDisplay", protectedPermission == null ? JSONObject.NULL : protectedPermission)
                .put("protectedDisplayPermissionError", protectedPermissionError == null ? JSONObject.NULL : protectedPermissionError)
                .put("canCreateAlwaysUnlockedDisplay", unlockedPermission == null ? JSONObject.NULL : unlockedPermission)
                .put("alwaysUnlockedPermissionError", unlockedPermissionError == null ? JSONObject.NULL : unlockedPermissionError)
                .put("catalogError", catalogError == null ? JSONObject.NULL : catalogError);
    }

    JSONObject tasks(final Integer displayFilter) throws JSONException {
        final JSONObject arguments = new JSONObject();
        if (displayFilter != null) {
            arguments.put("displayId", displayFilter.intValue());
        }
        return tasks(arguments);
    }

    JSONObject tasks(final JSONObject arguments) throws JSONException {
        final JSONObject args = arguments == null
                ? new JSONObject() : arguments;
        final Integer displayFilter = optionalInteger(args, "displayId");
        final String packageFilter = normalized(args, "package");
        final String modeFilter = normalized(args, "mode");
        final String query = normalized(args, "query").toLowerCase(Locale.ROOT);
        final int limit = pageLimit(args);
        final int offset = pageOffset(args);
        var frames = AutomationWorkspaces.frames();
        final TaskRepository.Snapshot snapshot = AutomationWorkspaces.project(TaskRepository.loadAllNow(), frames);
        final DesktopWindowObservation windows = DesktopWindowObservation.capture();
        final List<TaskRepository.TaskEntry> filtered = new ArrayList<>();
        if (snapshot.available) {
            for (final TaskRepository.TaskEntry task : snapshot.tasks) {
                if (displayFilter != null
                        && task.displayId != displayFilter.intValue()) {
                    continue;
                }
                if (!packageFilter.isEmpty()
                        && !packageFilter.equals(task.packageName)) {
                    continue;
                }
                if (!modeFilter.isEmpty()
                        && !DesktopLaunchMode.matchesWindowingMode(
                                modeFilter, task.windowingMode)) {
                    continue;
                }
                if (!query.isEmpty()
                        && !task.packageName.toLowerCase(Locale.ROOT)
                                .contains(query)
                        && !task.componentName.toLowerCase(Locale.ROOT)
                                .contains(query)) {
                    continue;
                }
                filtered.add(task);
            }
        }
        final JSONArray tasks = new JSONArray();
        final var graphicalTasks = AutomationGraphics.taskLinks();
        final int end = pageEnd(filtered.size(), offset, limit);
        for (int index = Math.min(offset, filtered.size());
                index < end; index++) {
            final TaskRepository.TaskEntry task = filtered.get(index);
            var frame = frames.get(task.taskId);
            tasks.put(AutomationWorkspaces.describe(taskJson(task, windows.health(AutomationWorkspaces.client(task, frame))), frame)
                    .put("graphics", AutomationGraphics.nullable(graphicalTasks.get(task.taskId)))
                    .put("ownership", frame == null ? ApplicationTaskPlacement.ownership(task, snapshot) : "magicdesk"));
        }
        return new JSONObject()
                .put("generatedAtMillis", System.currentTimeMillis())
                .put("available", snapshot.available)
                .put("error", snapshot.error)
                .put("windows", windows.toJson())
                .put("tasks", tasks)
                .put("items", tasks)
                .put("count", tasks.length())
                .put("total", filtered.size())
                .put("nextCursor", end < filtered.size()
                        ? Integer.toString(end) : JSONObject.NULL);
    }

    JSONObject apps() throws JSONException {
        return apps(new JSONObject());
    }

    JSONObject apps(final JSONObject arguments) throws JSONException {
        final JSONObject args = arguments == null
                ? new JSONObject() : arguments;
        final String packageFilter = normalized(args, "package");
        final String query = normalized(args, "query").toLowerCase(Locale.ROOT);
        final int limit = pageLimit(args);
        final int offset = pageOffset(args);
        final List<AppRow> rows = new ArrayList<>();
        final AppProfile profile = AppProfile.current(mContext);
        final LauncherApps launcherApps =
                mContext.getSystemService(LauncherApps.class);
        if (launcherApps != null) {
            final List<LauncherActivityInfo> activities =
                    launcherApps.getActivityList(packageFilter.isEmpty() ? null : packageFilter,
                            Process.myUserHandle());
            final Set<String> seen = new HashSet<>();
            for (final LauncherActivityInfo activity : activities) {
                final String component = activity.getComponentName()
                        .flattenToShortString();
                if (!seen.add(component)) {
                    continue;
                }
                final CharSequence label = activity.getLabel();
                final String packageName = activity.getComponentName()
                        .getPackageName();
                final String resolvedLabel = label == null
                        ? packageName : label.toString();
                if (!query.isEmpty()
                        && !packageName.toLowerCase(Locale.ROOT).contains(query)
                        && !component.toLowerCase(Locale.ROOT).contains(query)
                        && !resolvedLabel.toLowerCase(Locale.ROOT)
                                .contains(query)) {
                    continue;
                }
                rows.add(new AppRow(packageName, component, resolvedLabel));
            }
        }
        rows.sort(Comparator
                .comparing((AppRow row) -> row.label.toLowerCase(Locale.ROOT))
                .thenComparing(row -> row.component));
        final JSONArray result = new JSONArray();
        final int end = pageEnd(rows.size(), offset, limit);
        for (int index = Math.min(offset, rows.size()); index < end; index++) {
            final AppRow row = rows.get(index);
            result.put(new JSONObject()
                    .put("package", row.packageName)
                    .put("userId", profile.userId)
                    .put("profileSerialNumber", profile.serialNumber)
                    .put("appIdentity", profile.application(row.packageName).persistentKey())
                    .put("component", row.component)
                    .put("label", row.label));
        }
        return new JSONObject()
                .put("generatedAtMillis", System.currentTimeMillis())
                .put("apps", result)
                .put("items", result)
                .put("count", result.length())
                .put("total", rows.size())
                .put("nextCursor", end < rows.size()
                        ? Integer.toString(end) : JSONObject.NULL);
    }

    JSONObject appPresentation(final JSONObject arguments)
            throws JSONException {
        return appPresentation(AutomationJsonArguments.requiredApplication(mContext, arguments));
    }

    JSONObject appPresentation(final AppIdentity application)
            throws JSONException {
        AppPresentationProfileManager.requireUserApplication(application);
        final AppPresentationProfile profile =
                AppPresentationProfileStore.load(application);
        final JSONObject result = new JSONObject()
                .put("package", application.packageName)
                .put("appIdentity", application.persistentKey())
                .put("mode", profile == null ? "system" : "custom")
                .put("scalePercent", profile == null ? JSONObject.NULL : profile.scalePercent);
        final JSONArray displays = new JSONArray();
        for (final int displayId : DesktopRuntimeBridge.workspaceDisplayIds()) {
            final int density = DesktopTaskPresentationPolicy.displayDensityDpi(displayId);
            displays.put(new JSONObject().put("displayId", displayId)
                    .put("displayDensityDpi", density)
                    .put("expectedDensityDpi", DesktopTaskPresentationPolicy.expectedDensityDpi(profile, density))
                    .put("overrideDensityDpi", profile == null ? DesktopTaskDensity.INHERIT
                            : DesktopTaskPresentationPolicy.resolveDensityDpi(profile, density)));
        }
        result.put("displays", displays);
        return result;
    }

    JSONObject events(final long afterId, final int limit)
            throws JSONException {
        final DesktopAutomationEventJournal.Snapshot snapshot =
                DesktopAutomationEventJournal.snapshotWithCursor(Math.max(0L, afterId), limit);
        return new JSONObject()
                .put("latestId", snapshot.latestId)
                .put("events", snapshot.events);
    }

    JSONObject uiElements(final JSONObject arguments) throws JSONException {
        final JSONObject args = arguments == null
                ? new JSONObject() : arguments;
        final Integer requested = optionalInteger(args, "displayId");
        final int displayId = requested == null
                ? AutomationWorkspaces.singleOr(Display.DEFAULT_DISPLAY)
                : requested.intValue();
        if (displayId < Display.DEFAULT_DISPLAY) {
            throw new IllegalArgumentException("no active desktop display");
        }
        final DesktopAutomationUiRegistry.Snapshot snapshot =
                DesktopRuntimeBridge.getAutomationUiElements(
                        displayId,
                        normalized(args, "query"),
                        args.optBoolean("includeHidden", false));
        return snapshot.toJson()
                .put("generatedAtMillis", System.currentTimeMillis());
    }

    JSONObject diagnostics() throws JSONException {
        return diagnostics("full");
    }

    JSONObject diagnostics(String section) throws JSONException {
        var data = new JSONObject().put("section", section);
        return switch (section) {
            case "performance" -> data.put(section, WindowTransitionHealthDiagnostics.capture(mContext).json());
            case "transitions" -> {
                var queue = WindowTransitionHealthDiagnostics.captureShellTransitions();
                yield data.put(section, new JSONObject().put("state", queue.state.name()).put("detail", queue.detail));
            }
            case "services" -> data.put(section, RuntimeCapabilities.current(ShellAccess.currentSnapshot(),
                    TermuxIntegration.inspect(mContext)).toJson());
            case "full" -> data.put("report", CompatibilityDiagnostics.buildReport(mContext).text);
            default -> data.put("report", CompatibilityDiagnostics.section(mContext, section));
        };
    }

    JSONObject selfTest() throws JSONException {
        return selfTest(false);
    }

    JSONObject selfTest(final boolean includeReport) throws JSONException {
        final DesktopSelfTestRunState.Snapshot snapshot =
                DesktopSelfTestRunState.snapshot();
        final JSONObject saved = DesktopSelfTestResult.readSavedResult(mContext, includeReport);
        return selfTestJson(snapshot, saved);
    }

    static JSONObject selfTestJson(final DesktopSelfTestRunState.Snapshot snapshot,
            final JSONObject saved) throws JSONException {
        final JSONObject run = snapshot.toJson()
                .put("buildId", BuildConfig.SOURCE_ID);
        final JSONObject checks = snapshot.progress.checksJson();
        final java.util.Iterator<String> keys = checks.keys();
        while (keys.hasNext()) {
            final String key = keys.next();
            run.put(key, checks.get(key));
        }
        return new JSONObject().put("currentRun", run)
                .put("lastCompletedResult", saved == null ? JSONObject.NULL : saved);
    }

    private static Object homeLeaseJson() throws JSONException {
        final DesktopHomeRoleLease.State lease = DesktopHomeRoleLease.snapshot();
        return lease == null ? JSONObject.NULL : new JSONObject()
                .put("phase", lease.phase.name().toLowerCase(Locale.ROOT))
                .put("homeRole", lease.homeRole)
                .put("closingDisplayId", lease.closingDisplayId)
                .put("workspaceDisplays", new JSONArray(lease.targets.stream()
                        .map(target -> target.workspaceDisplayId).toList()));
    }

    private JSONObject sessionJson(
            final DesktopSessionSnapshot session,
            final DesktopDisplayTarget target) throws JSONException {
        final int displayId = target.workspaceDisplayId;
        final DesktopUiSnapshot ui = DesktopRuntimeBridge.getAutomationUiSnapshot(displayId);
        final JSONObject result = new JSONObject()
                .put("id", session.workspace().id)
                .put("ui", uiJson(ui))
                .put("active", session.hasHost())
                .put("starting", !session.hasHost())
                .put("displayId", displayId)
                .put("outputDisplayId", target.output.displayId)
                .put("controlsInput", displayId == MagicDeskRuntime.inputDisplayId())
                .put("hostTaskId", session.hostTaskId());
        result.put("target", new JSONObject()
                .put("workspaceDisplayId", target.workspaceDisplayId)
                .put("output", new JSONObject()
                        .put("displayId", target.output.displayId)
                        .put("kind", target.output.kind.name().toLowerCase(Locale.ROOT))
                        .put("profileKey", target.output.profileKey)
                        .put("activationSource", target.output.activationSource.diagnosticLabel)));
        if (displayId >= Display.DEFAULT_DISPLAY) {
            result.put("wallpaperRendered", ui.wallpaperRendered)
                    .put("fallbackWallpaper", ui.fallbackWallpaper)
                    .put("taskbarVisible", ui.available ? ui.taskbarVisible : JSONObject.NULL)
                    .put("desktopWindowFocused",
                            DesktopRuntimeBridge
                                    .isDesktopWindowFocused(displayId));
        }
        return result;
    }

    private JSONObject displayJson(final Display target)
            throws JSONException {
        final Display display = mContext.createDisplayContext(target).getDisplay();
        final Point realSize = new Point();
        display.getRealSize(realSize);
        final DisplayMetrics metrics = new DisplayMetrics();
        display.getRealMetrics(metrics);
        final Display.Mode mode = display.getMode();
        final JSONArray modes = new JSONArray();
        for (final Display.Mode supported : display.getSupportedModes()) {
            modes.put(new JSONObject()
                    .put("modeId", supported.getModeId())
                    .put("width", supported.getPhysicalWidth())
                    .put("height", supported.getPhysicalHeight())
                    .put("refreshRate", supported.getRefreshRate()));
        }
        final Rect workArea = DesktopRuntimeBridge
                .getDesktopWorkAreaBounds(display.getDisplayId());
        return new JSONObject()
                .put("id", display.getDisplayId())
                .put("name", DisplayNames.name(display))
                .put("systemName", display.getName())
                .put("state", display.getState())
                .put("flags", String.format(Locale.ROOT,
                        "0x%x", display.getFlags()))
                .put("rotation", display.getRotation())
                .put("width", realSize.x)
                .put("height", realSize.y)
                .put("workArea", workArea == null
                        ? JSONObject.NULL : rectJson(workArea))
                .put("densityDpi", metrics.densityDpi)
                .put("mode", new JSONObject()
                        .put("modeId", mode.getModeId())
                        .put("width", mode.getPhysicalWidth())
                        .put("height", mode.getPhysicalHeight())
                        .put("refreshRate", mode.getRefreshRate()))
                .put("supportedModes", modes);
    }

    private static JSONObject taskJson(
            final TaskRepository.TaskEntry task,
            final DesktopWindowObservation.TaskHealth health)
            throws JSONException {
        return new JSONObject()
                .put("rootTaskId", task.rootTaskId)
                .put("taskId", task.taskId)
                .put("userId", task.userId)
                .put("displayId", task.displayId)
                .put("package", task.packageName)
                .put("component", task.componentName)
                .put("topActivity", task.topActivityName)
                .put("windowingMode", task.windowingMode)
                .put("mode", DesktopLaunchMode.semanticWindowingMode(
                        task.windowingMode))
                .put("bounds", rectJson(task.bounds))
                .put("home", task.home)
                .put("visible", task.visible)
                .put("active", task.active)
                .put("health", health.toJson());
    }

    static JSONObject rectJson(final Rect rect)
            throws JSONException {
        return new JSONObject()
                .put("left", rect.left)
                .put("top", rect.top)
                .put("right", rect.right)
                .put("bottom", rect.bottom);
    }

    static int pageEnd(final int total, final int offset, final int limit) {
        return (int) Math.min(total, (long) offset + limit);
    }

    private static int pageLimit(final JSONObject arguments) {
        final int limit = arguments.has("limit")
                ? AutomationJsonArguments.requiredInt(arguments, "limit") : 100;
        if (limit < 1 || limit > 200) {
            throw new IllegalArgumentException(
                    "limit must be between 1 and 200");
        }
        return limit;
    }

    private static int pageOffset(final JSONObject arguments) {
        final String cursor = normalized(arguments, "cursor");
        if (cursor.isEmpty()) {
            return 0;
        }
        try {
            final int offset = Integer.parseInt(cursor);
            if (offset < 0) {
                throw new NumberFormatException();
            }
            return offset;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("invalid cursor");
        }
    }

    private static Integer optionalInteger(
            final JSONObject arguments,
            final String name) {
        if (!arguments.has(name)) {
            return null;
        }
        return Integer.valueOf(AutomationJsonArguments.requiredInt(arguments, name));
    }

    private static String normalized(
            final JSONObject arguments,
            final String name) {
        return arguments.optString(name, "").trim();
    }

    private static final class AppRow {
        final String packageName;
        final String component;
        final String label;

        AppRow(
                final String packageName,
                final String component,
                final String label) {
            this.packageName = packageName;
            this.component = component;
            this.label = label;
        }
    }
}
