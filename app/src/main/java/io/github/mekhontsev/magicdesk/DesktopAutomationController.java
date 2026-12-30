package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.AutomationJsonArguments.requiredInt;
import static io.github.mekhontsev.magicdesk.AutomationJsonArguments.requiredLong;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.Display;
import android.view.MotionEvent;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;

/** Shared typed command boundary for UI-independent desktop automation. */
final class DesktopAutomationController {
    private static final long ACTION_TIMEOUT_MILLIS = 20_000L;
    private static final long LAUNCH_OBSERVE_TIMEOUT_MILLIS = 10_000L;
    private static final long MAX_WAIT_MILLIS = 60_000L;
    private static final long WAIT_RECHECK_MILLIS = 200L;

    private final Context mContext;
    private final DesktopAutomationStateReader mState;
    private final DesktopAutomationCapture mCapture;
    private final DesktopAutomationTraceManager mTraces;
    private final AndroidIntegrationGateway mAndroid;
    private final ClipboardAutomationGateway mClipboard;
    private final AndroidContentActionGateway mClipboardActions;
    private final Object mPointerLock = new Object();

    private int mPointerDisplayId = Display.INVALID_DISPLAY;
    private Point mPointerPosition;

    DesktopAutomationController(final Context context) {
        if (context == null) {
            throw new IllegalArgumentException("context is required");
        }
        mContext = context.getApplicationContext();
        mState = new DesktopAutomationStateReader(mContext);
        mCapture = new DesktopAutomationCapture(mContext);
        mTraces = new DesktopAutomationTraceManager(mState);
        mAndroid = new AndroidIntegrationGateway(mContext);
        mClipboard = new ClipboardAutomationGateway(mContext);
        mClipboardActions = new AndroidContentActionGateway(
                mContext, mAndroid);
    }

    DesktopAutomationStateReader stateReader() {
        return mState;
    }

    DesktopAutomationResult execute(
            final String actionName,
            final JSONObject arguments,
            final boolean developerToolsEnabled) {
        final DesktopAutomationAction action =
                DesktopAutomationAction.parse(actionName);
        if (action == null) {
            return record(actionName, DesktopAutomationResult.failure(
                    DesktopAutomationErrorCode.UNKNOWN_ACTION,
                    "unknown automation action", false));
        }
        if (action.developerOnly && !developerToolsEnabled) {
            return record(action.wireName, DesktopAutomationResult.failure(
                    DesktopAutomationErrorCode.TOOL_DISABLED,
                    "developer automation tools are disabled", false));
        }
        try {
            final JSONObject args = arguments == null
                    ? new JSONObject() : arguments;
            final DesktopAutomationResult result;
            switch (action) {
                case START_DESKTOP:
                    if (args.has("portable") && !args.has("displayId")) {
                        throw new IllegalArgumentException("portable requires displayId");
                    }
                    result = startDesktop(args);
                    break;
                case CREATE_DISPLAY:
                    result = createDisplay(args);
                    break;
                case SELECT_DISPLAY_VIEWER:
                    result = selectDisplayViewer(args);
                    break;
                case REMOVE_DISPLAY:
                    result = removeDisplay(args);
                    break;
                case CONTROL_DISPLAY:
                    final int inputDisplay = requiredInt(args, "displayId");
                    if (inputDisplay < -1) { throw new IllegalArgumentException("invalid input display"); }
                    result = awaitTaskAction(callback -> MagicDeskRuntime.selectInputDisplay(inputDisplay, callback));
                    if (result.success) { result.data.put("accepted", true).put("displayId", inputDisplay); }
                    break;
                case MOVE_TASK:
                    final int movingId = requiredInt(args, "taskId");
                    if (AutomationWorkspaces.frame(movingId) != null)
                        throw new IllegalArgumentException("Close this desktop window before moving its application");
                    final ToolLaunchTarget moveTarget = AutomationWorkspaces.placement(args);
                    if (moveTarget.desktop && BuiltInWindowRegistry.composed(moveTarget.displayId, null) != null)
                        throw new IllegalArgumentException("Use launch_app to request a window on this desktop");
                    final DesktopLaunchPresentation movePresentation = AndroidIntegrationRequest.parsePresentation(
                            args, DesktopTaskInstancePolicy.REUSE_EXISTING);
                    final TaskRepository.TaskEntry moving = findActionTask(movingId);
                    result = moving == null ? taskNotFound(movingId)
                            : awaitTaskAction(callback -> ApplicationTaskPlacement.place(moving,
                                    moveTarget, optionalString(args, "uniqueId", null), movePresentation,
                                    callback));
                    if (result.success) {
                        result.data.put("accepted", true).put("taskId", moving.taskId)
                                .put("displayId", requiredInt(args, "displayId"));
                    }
                    break;
                case CLOSE_DESKTOP:
                    result = closeDesktop(args);
                    break;
                case LAUNCH_APP:
                    result = launchApp(args);
                    break;
                case SET_APP_PRESENTATION:
                    result = setAppPresentation(args);
                    break;
                case RESET_APP_PRESENTATION:
                    result = resetAppPresentation(args);
                    break;
                case QUERY_INTENT_HANDLERS:
                    result = mAndroid.queryIntentHandlers(args);
                    break;
                case LAUNCH_INTENT:
                    result = mAndroid.launchIntent(args);
                    break;
                case OPEN_URI:
                    result = mAndroid.openUri(args);
                    break;
                case OPEN_FILE:
                    result = mAndroid.openFile(args);
                    break;
                case SHARE:
                    result = mAndroid.share(args);
                    break;
                case LIST_ANDROID_ACTIONS:
                    result = mAndroid.listDesktopActions();
                    break;
                case INVOKE_ANDROID_ACTION:
                    result = mAndroid.invokeDesktopAction(args);
                    break;
                case GET_ACTIVITY_HISTORY:
                    result = mAndroid.getActivityCompatibilityHistory(args);
                    break;
                case SEND_BROADCAST:
                    result = mAndroid.sendBroadcast(args);
                    break;
                case START_SERVICE:
                    result = mAndroid.startService(args);
                    break;
                case LIST_APP_ACTIONS:
                    result = mAndroid.listAppActions(args);
                    break;
                case INVOKE_APP_ACTION:
                    result = mAndroid.invokeAppAction(args);
                    break;
                case LIST_NOTIFICATIONS:
                    result = mAndroid.listNotifications(args);
                    break;
                case INVOKE_NOTIFICATION:
                    result = mAndroid.invokeNotification(args);
                    break;
                case GET_INTENT_RESULT:
                    result = mAndroid.getActivityResult(args);
                    break;
                case SEARCH_APP_FUNCTIONS:
                    result = mAndroid.searchAppFunctions(args);
                    break;
                case EXECUTE_APP_FUNCTION:
                    result = mAndroid.executeAppFunction(args);
                    break;
                case READ_CLIPBOARD_TEXT:
                    result = mClipboard.readText(args);
                    break;
                case WRITE_CLIPBOARD_TEXT:
                    result = mClipboard.writeText(args);
                    break;
                case OPEN_CLIPBOARD_CONTENT:
                    result = mClipboardActions.openClipboard(
                            mAndroid.launchTarget(args).displayId);
                    break;
                case SHARE_CLIPBOARD_CONTENT:
                    result = mClipboardActions.shareClipboard(
                            mAndroid.launchTarget(args).displayId);
                    break;
                case CLEAR_CLIPBOARD:
                    result = mClipboard.clear();
                    break;
                case LAUNCH_DESKTOP_ENTRY:
                    result = launchDesktopEntry(args);
                    break;
                case LIST_DESKTOP_ENTRIES:
                    result = listDesktopEntries(args);
                    break;
                case FOCUS_TASK:
                    result = focusTask(requiredInt(args, "taskId"));
                    break;
                case CLOSE_TASK:
                    result = closeTask(requiredInt(args, "taskId"));
                    break;
                case FORCE_STOP_APP:
                    result = forceStopApp(args);
                    break;
                case SET_WINDOW_MODE:
                    result = setRawWindowMode(args);
                    break;
                case SET_WINDOW_BOUNDS:
                    result = setWindowBounds(args);
                    break;
                case ARRANGE_TASK:
                    result = arrangeTask(args);
                    break;
                case SHOW_START:
                    result = simpleRuntimeAction(
                            DesktopRuntimeBridge.showStart(optionalDisplayId(args)), "Start menu shown");
                    break;
                case SHOW_DESKTOP:
                    result = toggleDesktopWorkspace(args);
                    break;
                case OPEN_SETTINGS:
                    result = openSettings();
                    break;
                case OPEN_BUILTIN:
                    result = openBuiltin(args);
                    break;
                case CAPTURE_SCREENSHOT:
                    result = mCapture.screenshot(args);
                    break;
                case SAMPLE_PIXELS:
                    result = mCapture.samplePixels(args);
                    break;
                case GET_RECORDING_STATUS:
                    result = recordingStatus("screen recording status");
                    break;
                case START_RECORDING:
                    result = startRecording(args);
                    break;
                case STOP_RECORDING:
                    result = stopRecording();
                    break;
                case RUN_SELF_TEST:
                    result = runSelfTest(args);
                    break;
                case CANCEL_SELF_TEST:
                    result = cancelSelfTest(args);
                    break;
                case MOVE_POINTER:
                    result = movePointer(args);
                    break;
                case CLICK_POINTER:
                    result = clickPointer(args);
                    break;
                case INVOKE_UI_ACTION:
                    result = invokeUiAction(args);
                    break;
                case BEGIN_TRACE:
                    result = mTraces.begin(args);
                    break;
                case END_TRACE:
                    result = mTraces.end(args);
                    break;
                default:
                    result = DesktopAutomationResult.failure(
                            DesktopAutomationErrorCode.UNKNOWN_ACTION,
                            "unsupported automation action", false);
                    break;
            }
            return record(action.wireName, result);
        } catch (IllegalArgumentException error) {
            return record(action.wireName,
                    DesktopAutomationResult.failure(
                            DesktopAutomationErrorCode.INVALID_ARGUMENT,
                            error.getMessage(), false));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return record(action.wireName,
                    DesktopAutomationResult.outcomeUnknown(
                            "automation action observation was interrupted", false, null));
        } catch (IOException | JSONException | RuntimeException error) {
            return record(action.wireName,
                    DesktopAutomationResult.failure(
                            DesktopAutomationErrorCode.ACTION_FAILED,
                            ShellAccess.usefulMessage(error), false));
        }
    }

    DesktopAutomationResult waitFor(
            final JSONObject arguments) {
        final JSONObject args = arguments == null
                ? new JSONObject() : arguments;
        final String condition = requiredString(args, "condition");
        if (args.has("windowTitle") || args.has("parentWindowId") || args.has("memberId") || args.has("memberType") || args.has("memberParentId"))
            AutomationGraphicsObservation.validate(condition, args);
        final long timeoutMillis = Math.max(
                1L,
                Math.min(
                        MAX_WAIT_MILLIS,
                        AutomationJsonArguments.optionalLong(args, "timeoutMillis", 10_000L)));
        final long deadline = SystemClock.uptimeMillis() + timeoutMillis;
        long observedEventId = DesktopAutomationEventJournal.latestId();
        JSONObject observation = new JSONObject();
        while (true) {
            try {
                observation = observeCondition(condition, args);
                if (observation.optBoolean("matched", false)) {
                    observation.put("waitExpired", false);
                    return record("wait_for_state",
                            DesktopAutomationResult.success(
                                    "condition matched", observation));
                }
            } catch (JSONException error) {
                return record("wait_for_state",
                        DesktopAutomationResult.failure(
                                DesktopAutomationErrorCode.INVALID_ARGUMENT,
                                error.getMessage(), false));
            }
            final long remaining = deadline - SystemClock.uptimeMillis();
            if (remaining <= 0L) {
                break;
            }
            try {
                observedEventId = DesktopAutomationEventJournal.awaitChange(
                        observedEventId,
                        waitInterval(condition, remaining,
                                observation.optBoolean("taskObservationRecheck", false)));
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return record("wait_for_state",
                        DesktopAutomationResult.failure(
                                DesktopAutomationErrorCode.ACTION_FAILED,
                                "wait was interrupted", true, observation));
            }
        }
        try {
            observation.put("timeoutMillis", timeoutMillis);
            observation.put("waitExpired", true);
        } catch (JSONException ignored) {
        }
        return record("wait_for_state", DesktopAutomationResult.success(
                "observation wait expired; the operation was not cancelled", observation));
    }

    static long waitInterval(final String condition, final long remaining,
            final boolean freshTaskObservation) {
        if (freshTaskObservation) {
            return Math.min(remaining, WAIT_RECHECK_MILLIS);
        }
        switch (condition) {
            case "ui_visible":
            case "ui_element_state":
            case "popup_state":
            case "taskbar_visible":
            case "wallpaper_rendered":
            // Input-window commits need not change a task or emit a UI journal event.
            case "app_ready":
            case "app_crashed":
            case "app_not_responding":
            case "system_dialog_visible":
                return Math.min(remaining, WAIT_RECHECK_MILLIS);
            default:
                return remaining;
        }
    }

    private DesktopAutomationResult startDesktop(JSONObject args)
            throws JSONException, IOException, InterruptedException {
        var engine = switch (optionalString(args, "engine", "")) {
            case "magicdesk" -> DesktopEngine.MAGICDESK;
            case "system" -> DesktopEngine.SYSTEM;
            case "" -> null;
            default -> throw new IllegalArgumentException("Unknown desktop engine");
        };
        if (engine == DesktopEngine.SYSTEM) RuntimeCapabilities.requireDesktop();
        if (args.has("displayId")) {
            if (args.has("target")) throw new IllegalArgumentException("use displayId or target, not both");
            return startDesktopOnDisplay(args, engine, requiredInt(args, "displayId"));
        }
        String target = optionalString(args, "target", "auto").toLowerCase(Locale.ROOT);
        if (engine == DesktopEngine.MAGICDESK || engine == null && !DesktopEngine.systemAvailable()) {
            int id = switch (target) {
                case "auto" -> Math.max(0, ExternalDisplayController.findExternalDisplayId());
                case "phone" -> Display.DEFAULT_DISPLAY;
                case "wired" -> ExternalDisplayController.findExternalDisplayId();
                case "wireless" -> ExternalDisplayController.findWirelessDisplayId();
                case "simulated" -> throw new IllegalArgumentException("Create a virtual display and use displayId");
                default -> throw new IllegalArgumentException("Unknown display target");
            };
            if (id < 0 || id == 0 && ("wired".equals(target) || "wireless".equals(target)))
                return DesktopAutomationResult.failure("No connected " + target + " display");
            return startDesktopOnDisplay(args, engine, id);
        }
        return startSystemDesktop(target);
    }

    private DesktopAutomationResult startSystemDesktop(final String rawTarget)
            throws JSONException, IOException {
        RuntimeCapabilities.requireDesktop();
        if (!ShellAccess.isReady()) {
            return DesktopAutomationResult.failure(
                    "shell command service is unavailable");
        }
        final String target = rawTarget.toLowerCase(Locale.ROOT);
        final boolean accepted;
        switch (target) {
            case "auto":
                accepted = DesktopOperations.showMagicDesk();
                break;
            case "phone":
                accepted = DesktopOperations.showDesktop(DesktopDisplayTarget.phone());
                break;
            case "simulated":
                accepted = DesktopOperations.showSimulatedDesktop();
                break;
            case "wired":
                if (ExternalDisplayController.findExternalDisplayId()
                                <= Display.DEFAULT_DISPLAY) {
                    return DesktopAutomationResult.failure(
                            "no connected wired display");
                }
                accepted = DesktopOperations.showWiredDesktop();
                break;
            case "wireless":
                final int wirelessDisplayId =
                        ExternalDisplayController.findWirelessDisplayId();
                if (wirelessDisplayId <= Display.DEFAULT_DISPLAY) {
                    return DesktopAutomationResult.failure(
                            "no connected wireless display");
                }
                accepted = DesktopOperations.showDesktop(
                        DesktopDisplayCatalog.require(wirelessDisplayId, null));
                break;
            default:
                throw new IllegalArgumentException(
                        "target must be auto, phone, simulated, wired, or wireless");
        }
        if (!accepted) return DesktopAutomationResult.failure("another desktop transition is in progress");
        return DesktopAutomationResult.success(
                "desktop start accepted",
                new JSONObject().put("target", target).put("engine", "system"));
    }

    private DesktopAutomationResult startDesktopOnDisplay(JSONObject args, DesktopEngine requested, int id)
            throws IOException, JSONException, InterruptedException {
        var display = DesktopDisplayCatalog.require(id, args.optString("uniqueId", null));
        var active = DesktopEngine.on(display, DesktopRuntimeBridge.workspaceDisplayIds());
        var engine = requested != null ? requested : active != null ? active.engine() : DesktopEngine.preferred(mContext, display);
        String name = engine.name().toLowerCase(Locale.ROOT);
        if (engine == DesktopEngine.SYSTEM) RuntimeCapabilities.requireDesktop();
        if (engine.requiresPortable(display, args.optBoolean("portable", false))) {
            final CountDownLatch completed = new CountDownLatch(1);
            final DesktopDisplayInfo[] source = new DesktopDisplayInfo[1];
            final String[] failure = new String[1];
            DesktopPresentationLauncher.start(mContext, display, engine, (value, error) -> {
                source[0] = value;
                failure[0] = error;
                completed.countDown();
            });
            final JSONObject output = new JSONObject().put("outputDisplayId", display.id)
                    .put("outputUniqueId", display.uniqueId).put("portable", true).put("engine", name);
            final DesktopAutomationResult pending = AutomationCallbackWait.await(completed,
                    ACTION_TIMEOUT_MILLIS, "portable desktop launch", false, output);
            if (pending != null) return pending;
            final JSONObject data = source[0] == null ? output : DesktopDisplayCatalog.json(source[0])
                    .put("outputDisplayId", display.id).put("outputUniqueId", display.uniqueId).put("portable", true).put("engine", name);
            return failure[0] == null ? DesktopAutomationResult.success("portable desktop presented", data)
                    : DesktopAutomationResult.failure(failure[0], data);
        }
        if (engine == DesktopEngine.MAGICDESK) {
            var completed = new CountDownLatch(1);
            var failure = new Throwable[1];
            var data = DesktopDisplayCatalog.json(display).put("engine", name);
            engine.launch(mContext, display, false, error -> {
                failure[0] = error;
                completed.countDown();
            });
            var pending = AutomationCallbackWait.await(completed, ACTION_TIMEOUT_MILLIS, "desktop launch", false, data);
            if (pending != null) return pending;
            return failure[0] == null ? DesktopAutomationResult.success("desktop started", data)
                    : DesktopAutomationResult.failure(ShellAccess.usefulMessage(failure[0]), data);
        }
        DesktopEngine.requireSystemDestination(id);
        if (!display.canHostDesktop) {
            throw new IllegalArgumentException("display cannot host a desktop");
        }
        if (!DesktopOperations.showDesktop(display)) {
            return DesktopAutomationResult.failure("another desktop transition is in progress");
        }
        return DesktopAutomationResult.success("desktop start accepted", DesktopDisplayCatalog.json(display).put("engine", name));
    }

    private DesktopAutomationResult createDisplay(final JSONObject args)
            throws JSONException, InterruptedException, IOException {
        if (args.has("sourceUniqueId") && !args.has("sourceDisplayId")) {
            throw new IllegalArgumentException("sourceUniqueId requires sourceDisplayId");
        }
        final DesktopDisplayInfo reference = args.has("sourceDisplayId") ? DesktopDisplayCatalog.require(
                requiredInt(args, "sourceDisplayId"), args.has("sourceUniqueId") ? args.getString("sourceUniqueId") : null) : null;
        final DisplayProfiles.CreationDefaults defaults = DisplayProfiles.creationDefaults(reference,
                new VirtualDisplaySpec(1920, 1080, 160));
        final VirtualDisplaySpec spec = defaults.spec(args.has("width") ? requiredInt(args, "width") : defaults.width,
                args.has("height") ? requiredInt(args, "height") : defaults.height,
                args.has("densityDpi") ? requiredInt(args, "densityDpi") : defaults.densityDpi,
                args.has("protectedContent") && args.getBoolean("protectedContent"))
                .withAlwaysUnlocked(args.has("alwaysUnlocked") && args.getBoolean("alwaysUnlocked"));
        final String type = optionalString(args, "type", "virtual");
        if (!type.equals("virtual") && !type.equals("overlay")) {
            throw new IllegalArgumentException("type must be virtual or overlay");
        }
        final CountDownLatch completed = new CountDownLatch(1);
        final DesktopDisplayInfo[] display = new DesktopDisplayInfo[1];
        final String[] failure = new String[1];
        DisplayOperations.createDisplay(spec, type.equals("overlay"), (value, error) -> {
            display[0] = value;
            failure[0] = error;
            completed.countDown();
        });
        final DesktopAutomationResult pending = AutomationCallbackWait.await(completed,
                ACTION_TIMEOUT_MILLIS, "display creation", false, null);
        if (pending != null) return pending;
        if (failure[0] != null) return DesktopAutomationResult.failure(failure[0], display[0] == null
                ? null : DesktopDisplayCatalog.json(display[0]).put("created", true));
        return display[0] == null ? DesktopAutomationResult.failure(failure[0])
                : DesktopAutomationResult.success("display created; desktop not started",
                        DesktopDisplayCatalog.json(display[0]));
    }

    private DesktopAutomationResult selectDisplayViewer(JSONObject args)
            throws JSONException {
        final String id = args.getString("viewerId");
        final Integer source = args.has("sourceDisplayId") ? requiredInt(args, "sourceDisplayId") : null;
        final CountDownLatch completed = new CountDownLatch(1);
        final Throwable[] failure = new Throwable[1];
        final BuiltInWindowLauncher.Callback callback = error -> {
            failure[0] = error;
            completed.countDown();
        };
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            final DisplayPresentations.Session session = DisplayPresentations.find(id);
            if (session == null) {
                callback.onComplete(new IllegalArgumentException("viewer does not exist"));
            } else if (source == null) DisplayPresentations.previous(session, callback);
            else DisplayPresentations.select(session, source, callback);
        });
        final DesktopAutomationResult pending = AutomationCallbackWait.await(completed,
                ACTION_TIMEOUT_MILLIS, "display viewer source selection", false,
                new JSONObject().put("viewerId", id));
        if (pending != null) return pending;
        return failure[0] == null ? DesktopAutomationResult.success("viewer change completed",
                new JSONObject().put("viewerId", id).put("presentations", DisplayPresentations.snapshot()))
                : DesktopAutomationResult.failure(ShellAccess.usefulMessage(failure[0]));
    }

    private DesktopAutomationResult removeDisplay(final JSONObject args)
            throws IOException, JSONException, InterruptedException {
        final int displayId = requiredInt(args, "displayId");
        final String uniqueId = args.getString("uniqueId");
        DisplayRemovalRequests.validate(displayId, uniqueId);
        final JSONObject identity = new JSONObject().put("id", displayId).put("uniqueId", uniqueId);
        final CountDownLatch completed = new CountDownLatch(1);
        final boolean[] success = new boolean[1];
        DesktopOperations.removeVirtualDisplay(displayId, uniqueId, value -> {
            success[0] = value;
            completed.countDown();
        });
        final DesktopAutomationResult pending = AutomationCallbackWait.await(completed,
                ACTION_TIMEOUT_MILLIS, "display removal", true,
                new JSONObject().put("displayId", displayId).put("uniqueId", uniqueId));
        if (pending != null) return pending;
        return success[0] ? DesktopAutomationResult.success("display released or already absent",
                identity.put("accepted", true))
                : DesktopAutomationResult.failure("could not remove display");
    }

    private DesktopAutomationResult closeDesktop(final JSONObject args)
            throws InterruptedException {
        int id = optionalDisplayId(args);
        var host = BuiltInWindowRegistry.composed(id, null);
        if (host != null) return AutomationMainThread.await(AutomationMainThread.submit(() -> {
            if (BuiltInWindowRegistry.composed(id, null) != host) throw new IllegalStateException("Desktop changed");
            host.composedWindows().requestClose();
            return new JSONObject().put("accepted", true).put("displayId", id)
                    .put("confirmationRequired", !host.isFinishing());
        }), "close desktop", false);
        final DesktopDisplayTarget target = DesktopRuntimeBridge.getDesktopTarget(id);
        if (target == null) {
            return DesktopAutomationResult.failure(
                    DesktopAutomationErrorCode.DESKTOP_NOT_ACTIVE,
                    "no active desktop session", true);
        }
        final CountDownLatch completed = new CountDownLatch(1);
        final boolean[] success = new boolean[1];
        DesktopOperations.closeDesktop(target, DesktopCloseMode.CONTROL_PANEL, value -> {
            success[0] = value;
            completed.countDown();
        });
        final DesktopAutomationResult pending = AutomationCallbackWait.await(completed,
                ACTION_TIMEOUT_MILLIS, "desktop close", false, null);
        if (pending != null) return pending;
        return success[0]
                ? DesktopAutomationResult.success(
                        "desktop closed", new JSONObject())
                : DesktopAutomationResult.failure(
                        DesktopAutomationErrorCode.ACTION_FAILED,
                        "desktop close failed", true);
    }

    private DesktopAutomationResult launchApp(final JSONObject args)
            throws IOException, JSONException, InterruptedException {
        final AppIdentity application = AutomationJsonArguments.requiredApplication(mContext, args);
        final String packageName = application.packageName;
        final AppLaunchTarget target = AutomationJsonArguments.applicationTarget(application, args);
        final ToolLaunchTarget placement = AutomationWorkspaces.placement(args);
        final int displayId = placement.displayId;
        final DesktopLaunchPresentation presentation =
                AndroidIntegrationRequest.parsePresentation(
                        args, DesktopTaskInstancePolicy.REUSE_EXISTING);
        if (!placement.desktop) {
            return mAndroid.launchApplication(application, target, presentation, placement);
        }
        placement.requireCurrent(DesktopEngine::has);
        final DesktopActivityLaunchResult result =
                DesktopRuntimeBridge.launchApplicationObserved(
                        application, target,
                        presentation,
                        displayId,
                        LAUNCH_OBSERVE_TIMEOUT_MILLIS);
        if (!result.succeeded()) {
            return result.isDefinitiveFailure() ? DesktopAutomationResult.failure(result.error)
                    : DesktopAutomationResult.outcomeUnknown(result.error, false,
                            new JSONObject().put("displayId", displayId).put("package", packageName));
        }
        if (!result.hasObservedTask()) {
            return DesktopAutomationResult.outcomeUnknown(
                    "application launch completed without an observed task",
                    false, new JSONObject().put("displayId", displayId).put("package", packageName));
        }
        final DesktopTaskLaunchObservation observation =
                DesktopTaskLaunchObservation.await(
                        LaunchActivityIdentity.resolve(
                                AppProfile.requireCurrent(mContext, application).userId,
                                mContext.getPackageManager(), target),
                        presentation.mode,
                        displayId,
                        result.taskId,
                        LAUNCH_OBSERVE_TIMEOUT_MILLIS);
        if (observation.task == null) {
            return DesktopAutomationResult.outcomeUnknown(
                    observation.error,
                    false,
                    new JSONObject()
                            .put("package", packageName)
                .put("appIdentity", application.persistentKey())
                            .put("displayId", displayId)
                            .put("taskId", result.taskId));
        }
        final TaskRepository.TaskEntry launchedTask = observation.task;
        final JSONObject data = new JSONObject()
                .put("package", packageName)
                .put("appIdentity", application.persistentKey())
                .put("displayId", displayId)
                .put("mode", presentation.mode.wireName)
                .put("instance", presentation.instancePolicy.wireName)
                .put("taskObserved", true)
                .put("taskId", launchedTask.taskId)
                .put("transportTaskId", result.taskId)
                .put("reused", result.reused)
                .put("observedComponent", launchedTask.componentName)
                .put("observedTopActivity", launchedTask.topActivityName)
                .put("observedActivityType", launchedTask.activityType)
                .put("observedMode", DesktopLaunchMode
                        .semanticWindowingMode(launchedTask.windowingMode))
                .put("nativeWindowingMode", launchedTask.windowingMode)
                .put("bounds", rectJson(launchedTask.bounds));
        if (args.has("bounds")) {
            data.put("requestedBounds", args.getJSONObject("bounds"));
        }
        AutomationWorkspaces.describe(data, AutomationWorkspaces.frame(launchedTask.taskId));
        data.put("health", DesktopWindowObservation.capture()
                .health(AutomationWorkspaces.client(launchedTask))
                .toJson());
        return DesktopAutomationResult.success(
                "application launched",
                data);
    }

    private DesktopAutomationResult setAppPresentation(final JSONObject args)
            throws InterruptedException, JSONException {
        final AppIdentity application = AutomationJsonArguments.requiredApplication(mContext, args);
        final int scalePercent = requiredInt(args, "scalePercent");
        AppPresentationProfileManager.requireUserApplication(application);
        if (!AppPresentationProfile.isValidScale(scalePercent)) {
            throw new IllegalArgumentException(
                    "scalePercent must be between "
                            + AppPresentationProfile.MIN_SCALE_PERCENT
                            + " and "
                            + AppPresentationProfile.MAX_SCALE_PERCENT);
        }
        final DesktopAutomationResult applied = awaitTaskAction(callback ->
                AppPresentationProfileManager.setScale(
                        application, scalePercent, callback));
        return withAppPresentation(applied, application);
    }

    private DesktopAutomationResult resetAppPresentation(
            final JSONObject args) throws InterruptedException, JSONException {
        final AppIdentity application = AutomationJsonArguments.requiredApplication(mContext, args);
        AppPresentationProfileManager.requireUserApplication(application);
        final DesktopAutomationResult applied = awaitTaskAction(callback ->
                AppPresentationProfileManager.reset(application, callback));
        return withAppPresentation(applied, application);
    }

    private DesktopAutomationResult withAppPresentation(
            final DesktopAutomationResult result,
            final AppIdentity application) throws JSONException {
        if (!result.success) {
            return result;
        }
        return DesktopAutomationResult.success(
                result.message,
                mState.appPresentation(application));
    }

    private DesktopAutomationResult launchDesktopEntry(final JSONObject args)
            throws IOException, JSONException {
        final String desktopPath = requiredString(args, "desktopPath");
        final DesktopEntrySource source = DesktopEntrySource.parse(optionalString(args, "source", "desktop"));
        final ToolLaunchTarget target = AutomationWorkspaces.placement(args);
        final DesktopEntry entry = source.read(mContext, desktopPath);
        if (entry instanceof DesktopFolderShortcut) {
            JSONObject launch = new JSONObject(args.toString()).put("intentUri",
                    FileManagerActivity.createIntent(mContext, ((DesktopFolderShortcut) entry).targetPath)
                            .toUri(Intent.URI_INTENT_SCHEME));
            DesktopAutomationResult result = mAndroid.launchIntent(launch);
            result.data.put("kind", "folder");
            return result;
        }
        if (entry instanceof DesktopWebShortcut web) {
            DesktopAutomationResult result = mAndroid.openUri(new JSONObject(args.toString()).put("uri", web.url));
            result.data.put("kind", "web");
            return result;
        }
        if (!(entry instanceof DesktopApplicationShortcut application))
            throw new IllegalArgumentException("unsupported .desktop entry type");
        final DesktopLaunchRequest request = ApplicationEntryLauncher.present(
                DesktopLaunchRequest.from(application, launchArguments(args), desktopPath), target,
                AndroidIntegrationRequest.parsePresentation(args, DesktopTaskInstancePolicy.REUSE_EXISTING));
        final CountDownLatch completed = new CountDownLatch(1);
        final Throwable[] failure = new Throwable[1];
        final String uniqueId = DesktopDisplayCatalog.require(target.displayId, null).uniqueId;
        ApplicationEntryLauncher.launch(mContext, request, target, uniqueId, () -> true, error -> {
            failure[0] = error;
            completed.countDown();
        });
        final JSONObject data = new JSONObject().put("kind", "application").put("source", source.wireName)
                .put("desktopPath", desktopPath).put("displayId", target.displayId)
                .put("placement", target.desktop ? "desktop" : "display");
        EventDrivenWaits.noteFrameworkWait(EventDrivenWaits.Reason.ACTIVITY_LAUNCH_RESULT);
        final DesktopAutomationResult pending = AutomationCallbackWait.await(completed,
                ACTION_TIMEOUT_MILLIS, "desktop entry launch", false, data);
        if (pending != null) return pending;
        if (failure[0] != null) return DesktopAutomationResult.failure(ShellAccess.usefulMessage(failure[0]), data);
        return DesktopAutomationResult.success("desktop entry launch accepted", data.put("accepted", true)
                .put("nextAction", "Observe list_tasks and get_state; acceptance does not prove that the application is ready."));
    }

    private DesktopAutomationResult listDesktopEntries(JSONObject args) throws IOException, JSONException {
        DesktopEntrySource source = DesktopEntrySource.parse(optionalString(args, "source", "desktop"));
        String query = optionalString(args, "query", "").toLowerCase(Locale.ROOT);
        int limit = args.has("limit") ? requiredInt(args, "limit") : 100;
        if (limit < 1 || limit > 256) throw new IllegalArgumentException("limit must be between 1 and 256");
        var entries = source.load(mContext).stream().filter(entry -> query.isEmpty()
                || entry.shortcut.name.toLowerCase(Locale.ROOT).contains(query)
                || entry.desktopFilePath.toLowerCase(Locale.ROOT).contains(query)).toList();
        var values = new org.json.JSONArray();
        for (var entry : entries.stream().limit(limit).toList()) {
            values.put(new JSONObject().put("name", entry.shortcut.name).put("source", source.wireName)
                    .put("desktopPath", entry.desktopFilePath).put("backend", entry.shortcut.execBackend.wireName)
                    .put("terminal", entry.shortcut.terminal)
                    .put("graphics", entry.shortcut.graphics == null ? JSONObject.NULL : new JSONObject()
                            .put("protocol", entry.shortcut.graphics.protocol().wireName)
                            .put("mode", entry.shortcut.graphics.desktop() ? "desktop" : "application")));
        }
        return DesktopAutomationResult.success("desktop application catalog", new JSONObject()
                .put("entries", values).put("source", source.wireName).put("total", entries.size())
                .put("truncated", entries.size() > limit));
    }

    private static DesktopLaunchArguments launchArguments(
            final JSONObject args) throws JSONException {
        final org.json.JSONArray files = args.optJSONArray("files");
        if (files == null || files.length() == 0) {
            return DesktopLaunchArguments.empty();
        }
        DesktopLaunchArguments.requireCount(files.length());
        final List<String> paths = new ArrayList<>(files.length());
        for (int index = 0; index < files.length(); index++) {
            paths.add(files.getString(index));
        }
        return DesktopLaunchArguments.files(paths);
    }

    private DesktopAutomationResult focusTask(final int taskId)
            throws IOException, InterruptedException {
        var frame = AutomationWorkspaces.frame(taskId);
        if (frame != null) return AutomationWorkspaces.act(frame, window -> window.workspace.activate(window));
        final TaskRepository.TaskEntry task = findActionTask(taskId);
        if (task == null) {
            return taskNotFound(taskId);
        }
        final DesktopAutomationResult result = awaitTaskAction(
                callback -> MagicDeskRuntime.focusDesktopTask(
                        task.displayId, task.taskId, callback));
        if (!result.success) {
            return result;
        }
        try {
            return DesktopAutomationResult.success(
                    result.message,
                    new JSONObject()
                            .put("taskId", taskId)
                            .put("workspaceOperation", "activate")
                            .put("transitionPath", "managed-workspace")
                            .put("focusConverged", true));
        } catch (JSONException error) {
            return result;
        }
    }

    private DesktopAutomationResult toggleDesktopWorkspace(final JSONObject args)
            throws InterruptedException {
        final int displayId = optionalDisplayId(args);
        var host = BuiltInWindowRegistry.composed(displayId, null);
        if (host != null) return AutomationMainThread.await(AutomationMainThread.submit(() -> {
            if (BuiltInWindowRegistry.composed(displayId, null) != host) throw new IllegalStateException("Desktop changed");
            host.composedWindows().showDesktop();
            return new JSONObject().put("transitionPath", "magicdesk").put("workspaceOperation", "toggle-desktop");
        }), "show desktop", false);
        final DesktopAutomationResult result = awaitTaskAction(callback -> {
            if (!MagicDeskRuntime.toggleDesktopWorkspace(displayId, callback)) {
                callback.onComplete(new TaskRepository.ActionResult(
                        false, "desktop UI is unavailable"));
            }
        });
        if (!result.success) {
            return result;
        }
        try {
            return DesktopAutomationResult.success(
                    result.message,
                    new JSONObject()
                            .put("workspaceOperation", "toggle-desktop")
                            .put("transitionPath", "managed-workspace")
                            .put("focusConverged", true));
        } catch (JSONException error) {
            return result;
        }
    }

    private DesktopAutomationResult closeTask(final int taskId)
            throws IOException, InterruptedException {
        var frame = AutomationWorkspaces.frame(taskId);
        if (frame != null) return AutomationWorkspaces.act(frame, window -> window.apply(DesktopWindowAction.CLOSE));
        final TaskRepository.TaskEntry task = findActionTask(taskId);
        if (task == null) {
            return taskNotFound(taskId);
        }
        return awaitTaskAction(callback ->
                MagicDeskRuntime.closeTask(task, callback));
    }

    private DesktopAutomationResult forceStopApp(final JSONObject args)
            throws IOException, InterruptedException, JSONException {
        if (args.has("taskId") == args.has("appIdentity")) {
            throw new IllegalArgumentException("Specify exactly one of taskId or appIdentity");
        }
        if (args.has("taskId")) {
            final int taskId = requiredInt(args, "taskId");
            final TaskRepository.TaskEntry task = findActionTask(taskId);
            if (task == null) return taskNotFound(taskId);
            return awaitTaskAction(callback -> MagicDeskRuntime.forceStopTaskApplication(task, callback));
        }
        final AppIdentity application = AutomationJsonArguments.requiredApplication(mContext, args);
        return awaitTaskAction(callback ->
                MagicDeskRuntime.forceStopApplication(application, callback));
    }

    private DesktopAutomationResult setRawWindowMode(final JSONObject args)
            throws IOException, JSONException, InterruptedException {
        final int taskId = requiredInt(args, "taskId");
        if (AutomationWorkspaces.frame(taskId) != null)
            throw new IllegalArgumentException("The private application stays fullscreen. Use arrange_task for its frame.");
        final TaskRepository.TaskEntry task = findActionTask(taskId);
        if (task == null) {
            return taskNotFound(taskId);
        }
        final String mode = requiredString(args, "mode")
                .toLowerCase(Locale.ROOT);
        final DesktopAutomationResult result;
        if ("fullscreen".equals(mode)) {
            result = awaitTaskAction(callback ->
                    TaskRepository.setFullscreen(task, callback));
        } else if ("windowed".equals(mode) || "freeform".equals(mode)) {
            final Rect bounds = readBounds(
                    args.optJSONObject("bounds"), task.displayId);
            result = awaitTaskAction(callback ->
                    TaskRepository.setFreeform(task, bounds, callback));
        } else {
            throw new IllegalArgumentException(
                    "mode must be windowed or fullscreen");
        }
        if (!result.success) {
            return result;
        }
        return DesktopAutomationResult.success(
                result.message,
                new JSONObject()
                        .put("taskId", taskId)
                        .put("mode", mode)
                        .put("transitionPath", "raw"));
    }

    private DesktopAutomationResult setWindowBounds(final JSONObject args)
            throws IOException, JSONException, InterruptedException {
        final int taskId = requiredInt(args, "taskId");
        var frame = AutomationWorkspaces.frame(taskId);
        if (frame != null) {
            var bounds = readExplicitBounds(requiredObject(args, "bounds"));
            return AutomationWorkspaces.act(frame, window ->
                    window.windowed(RelativeWindowBounds.from(bounds, window.workspace.area)));
        }
        final TaskRepository.TaskEntry task = findActionTask(taskId);
        if (task == null) {
            return taskNotFound(taskId);
        }
        final Rect bounds = readBounds(
                requiredObject(args, "bounds"), task.displayId);
        return awaitTaskAction(callback ->
                MagicDeskRuntime.setWindowBounds(
                        task.displayId, taskId, bounds, callback));
    }

    private DesktopAutomationResult openSettings() {
        return AutomationToolWindows.open(SettingsActivity.createIntent(mContext), new JSONObject());
    }

    private DesktopAutomationResult openBuiltin(final JSONObject args)
            throws JSONException {
        final String builtin = requiredString(args, "builtin")
                .toLowerCase(Locale.ROOT);
        return AutomationToolWindows.open(ToolApplications.intent(mContext, builtin), args);
    }

    private DesktopAutomationResult arrangeTask(final JSONObject args)
            throws IOException, JSONException {
        final int taskId = requiredInt(args, "taskId");
        var frame = AutomationWorkspaces.frame(taskId);
        final String arrangement = requiredString(args, "arrangement")
                .toLowerCase(Locale.ROOT);
        final DesktopWindowAction shortcut;
        switch (arrangement) {
            case "left":
                shortcut = DesktopWindowAction.SNAP_LEFT;
                break;
            case "right":
                shortcut = DesktopWindowAction.SNAP_RIGHT;
                break;
            case "top_left":
                shortcut = DesktopWindowAction.SNAP_TOP_LEFT;
                break;
            case "top_right":
                shortcut = DesktopWindowAction.SNAP_TOP_RIGHT;
                break;
            case "bottom_left":
                shortcut = DesktopWindowAction.SNAP_BOTTOM_LEFT;
                break;
            case "bottom_right":
                shortcut = DesktopWindowAction.SNAP_BOTTOM_RIGHT;
                break;
            case "minimize":
                if (frame == null) throw new IllegalArgumentException("minimize requires a MagicDesk window");
                return AutomationWorkspaces.act(frame, window -> window.workspace.minimize(window));
            case "fullscreen":
                shortcut = DesktopWindowAction.FULLSCREEN;
                break;
            case "maximize":
                shortcut = frame == null ? DesktopWindowAction.FULLSCREEN : DesktopWindowAction.MAXIMIZE;
                break;
            case "restore":
                shortcut = frame == null ? DesktopWindowAction.RESTORE : DesktopWindowAction.UNMAXIMIZE;
                break;
            default:
                throw new IllegalArgumentException(
                        "arrangement must be left, right, top_left, top_right, "
                                + "bottom_left, bottom_right, minimize, maximize, fullscreen, or restore");
        }
        if (frame != null) return AutomationWorkspaces.act(frame, window -> window.apply(shortcut));
        final TaskRepository.TaskEntry task = findActionTask(taskId);
        if (task == null) return taskNotFound(taskId);
        if (!DesktopManagedTaskPolicy.acceptsWindowAction(task, shortcut)) {
            return DesktopAutomationResult.failure(DesktopAutomationErrorCode.ACTION_FAILED,
                    "Task " + taskId + " does not support " + arrangement
                            + " in windowing mode " + task.windowingMode, false);
        }
        if (!MagicDeskRuntime.arrangeTask(task.displayId, taskId, shortcut)) {
            return DesktopAutomationResult.failure(
                    DesktopAutomationErrorCode.HOST_UNAVAILABLE,
                    "desktop task runtime is unavailable", true);
        }
        return DesktopAutomationResult.success(
                "task arrangement accepted",
                new JSONObject()
                        .put("taskId", taskId)
                        .put("arrangement", arrangement));
    }

    private DesktopAutomationResult startRecording(final JSONObject args)
            throws JSONException {
        final DisplayRecordingController controller =
                DisplayRecordingController.get();
        if (!controller.requestStart(optionalDisplayId(args))) {
            return recordingStateFailure(
                    "screen recording is not idle", controller.snapshot());
        }
        return recordingStatus("screen recording start accepted");
    }

    private DesktopAutomationResult stopRecording()
            throws JSONException {
        final DisplayRecordingController controller =
                DisplayRecordingController.get();
        if (!controller.requestStop()) {
            return recordingStateFailure(
                    "screen recording is not active", controller.snapshot());
        }
        return recordingStatus("screen recording stop accepted");
    }

    private DesktopAutomationResult recordingStatus(final String message)
            throws JSONException {
        return DesktopAutomationResult.success(
                message,
                recordingJson(DisplayRecordingController.get().snapshot()));
    }

    private static DesktopAutomationResult recordingStateFailure(
            final String message,
            final DisplayRecordingController.Snapshot snapshot)
            throws JSONException {
        return DesktopAutomationResult.failure(
                DesktopAutomationErrorCode.ACTION_FAILED,
                message,
                true,
                recordingJson(snapshot));
    }

    private static JSONObject recordingJson(
            final DisplayRecordingController.Snapshot snapshot)
            throws JSONException {
        return new JSONObject()
                .put("state", snapshot.state.name()
                        .toLowerCase(Locale.ROOT))
                .put("message", snapshot.message);
    }

    private DesktopAutomationResult runSelfTest(final JSONObject args)
            throws JSONException {
        final AutomationDeviceState readiness = AutomationDeviceState.capture(mContext);
        final String unavailable = readiness.selfTestUnavailableReason();
        if (unavailable != null) {
            return DesktopAutomationResult.failure(
                    unavailable, readiness.toJson(ShellAccess.currentSnapshot().isReady()));
        }
        final String rawTarget = optionalString(args, "target", "simulated")
                .toLowerCase(Locale.ROOT);
        final DesktopSelfTestExecutionPolicy executionPolicy =
                DesktopSelfTestExecutionPolicy.parse(optionalString(
                        args, "mode", "full"));
        final DesktopSelfTestTarget target;
        DesktopDisplayOutput.Kind displayKind = null;
        switch (rawTarget) {
            case "phone":
                target = DesktopSelfTestTarget.PHONE;
                break;
            case "simulated":
                target = DesktopSelfTestTarget.SIMULATED;
                break;
            case "wired":
                target = DesktopSelfTestTarget.EXTERNAL;
                displayKind = DesktopDisplayOutput.Kind.WIRED;
                break;
            case "wireless":
                target = DesktopSelfTestTarget.EXTERNAL;
                displayKind = DesktopDisplayOutput.Kind.WIRELESS;
                break;
            default:
                throw new IllegalArgumentException(
                        "target must be phone, simulated, wired, or wireless");
        }
        final Intent intent = DiagnosticsActivity.createIntent(mContext)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(
                        DiagnosticsActivity.EXTRA_SELF_TEST_TARGET,
                        target.name())
                .putExtra(
                        DiagnosticsActivity.EXTRA_SELF_TEST_EXECUTION_POLICY,
                        executionPolicy.name());
        if (displayKind != null) {
            intent.putExtra(
                    DiagnosticsActivity.EXTRA_SELF_TEST_DISPLAY_KIND,
                    displayKind.name());
        }
        final long requestedAtMillis = System.currentTimeMillis();
        final long runId = DesktopSelfTestRunState.beginRequest(
                rawTarget, executionPolicy, requestedAtMillis);
        if (runId <= 0L) {
            return DesktopAutomationResult.failure(
                    DesktopAutomationErrorCode.ACTION_FAILED,
                    "another desktop self-test is already active",
                    true,
                    DesktopSelfTestRunState.snapshot().toJson());
        }
        intent.putExtra(DiagnosticsActivity.EXTRA_SELF_TEST_RUN_ID, runId);
        try {
            if (ShellAccess.isReady()) {
                ShellAccess.launchActivityOnDisplay(
                        intent, Display.DEFAULT_DISPLAY);
            } else {
                final ActivityOptions options = ActivityOptions.makeBasic();
                options.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
                mContext.startActivity(intent, options.toBundle());
            }
        } catch (IOException | RuntimeException error) {
            DesktopSelfTestRunState.complete(
                    runId,
                    false,
                    false,
                    System.currentTimeMillis(),
                    "could not launch diagnostics: "
                            + ShellAccess.usefulMessage(error),
                    DesktopSelfTestResult.lastModifiedMillis(mContext));
            throw new IllegalStateException(
                    "could not launch diagnostics", error);
        }
        return DesktopAutomationResult.success(
                "self-test launch accepted",
                DesktopSelfTestRunState.snapshot().toJson());
    }

    private DesktopAutomationResult cancelSelfTest(final JSONObject args)
            throws JSONException {
        final long runId = requiredLong(args, "runId");
        if (runId <= 0L) {
            throw new IllegalArgumentException("runId must be positive");
        }
        final DesktopSelfTestRunState.CancellationStatus status =
                DesktopSelfTestRunState.requestCancellation(runId);
        final JSONObject state = DesktopSelfTestRunState.snapshot().toJson()
                .put("cancellationStatus", status.name()
                        .toLowerCase(Locale.ROOT));
        switch (status) {
            case ACCEPTED:
                return DesktopAutomationResult.success(
                        "self-test cancellation requested", state);
            case ALREADY_REQUESTED:
                return DesktopAutomationResult.success(
                        "self-test cancellation was already requested", state);
            case RUN_MISMATCH:
                return DesktopAutomationResult.failure(
                        DesktopAutomationErrorCode.INVALID_ARGUMENT,
                        "runId does not identify the active self-test",
                        false,
                        state);
            case CLEANUP_STARTED:
                return DesktopAutomationResult.failure(
                        DesktopAutomationErrorCode.ACTION_FAILED,
                        "self-test cleanup has already started",
                        false,
                        state);
            case NOT_ACTIVE:
            default:
                return DesktopAutomationResult.failure(
                        DesktopAutomationErrorCode.ACTION_FAILED,
                        "no self-test is active",
                        false,
                        state);
        }
    }

    private DesktopAutomationResult movePointer(final JSONObject args)
            throws JSONException {
        final int displayId = optionalDisplayId(args);
        final int x = requiredInt(args, "x");
        final int y = requiredInt(args, "y");
        final boolean success = ShellAccess.injectPointerHoverAt(
                displayId, x, y);
        if (success) {
            synchronized (mPointerLock) {
                mPointerDisplayId = displayId;
                mPointerPosition = new Point(x, y);
            }
        }
        return success ? DesktopAutomationResult.success(
                "pointer hover injected",
                new JSONObject()
                        .put("accepted", true)
                        .put("displayId", displayId)
                        .put("x", x)
                        .put("y", y)
                        .put("systemCursorPositionVerified", false))
                : simpleRuntimeAction(false, "pointer hover injected");
    }

    private DesktopAutomationResult clickPointer(final JSONObject args) {
        final int displayId = optionalDisplayId(args);
        final String value = optionalString(args, "button", "primary");
        final int button;
        if ("primary".equalsIgnoreCase(value)
                || "left".equalsIgnoreCase(value)) {
            button = MotionEvent.BUTTON_PRIMARY;
        } else if ("secondary".equalsIgnoreCase(value)
                || "right".equalsIgnoreCase(value)) {
            button = MotionEvent.BUTTON_SECONDARY;
        } else {
            throw new IllegalArgumentException(
                    "button must be primary or secondary");
        }
        final Point positionedClick;
        synchronized (mPointerLock) {
            if (args.has("x") || args.has("y")) {
                final int x = UiSelector.integer(args, "x", -1, 0, 32768);
                final int y = UiSelector.integer(args, "y", -1, 0, 32768);
                if (x < 0 || y < 0) throw new IllegalArgumentException("both x and y are required");
                positionedClick = new Point(x, y);
            } else {
                positionedClick = mPointerDisplayId == displayId
                    && mPointerPosition != null
                            ? new Point(mPointerPosition) : null;
            }
            mPointerDisplayId = Display.INVALID_DISPLAY;
            mPointerPosition = null;
        }
        if (positionedClick != null) {
            return simpleRuntimeAction(
                    ShellAccess.injectPointerClickAt(
                            displayId,
                            positionedClick.x,
                            positionedClick.y,
                            button),
                    "pointer clicked");
        }
        return simpleRuntimeAction(
                MagicDeskRuntime.clickPointer(displayId, button),
                "pointer clicked");
    }

    private DesktopAutomationResult invokeUiAction(final JSONObject args)
            throws JSONException {
        final int displayId = optionalDisplayId(args);
        final String elementId = requiredString(args, "elementId");
        final String action = requiredString(args, "action")
                .toLowerCase(Locale.ROOT);
        final DesktopAutomationUiRegistry.ActionResult result =
                DesktopRuntimeBridge.invokeAutomationUiAction(
                        displayId, elementId, action);
        final JSONObject data = new JSONObject()
                .put("displayId", displayId)
                .put("elementId", elementId)
                .put("action", action)
                .put("accepted", result.completionKnown ? result.accepted : JSONObject.NULL)
                .put("completionKnown", result.completionKnown)
                .put("element", result.element);
        DesktopAutomationEventJournal.record(
                "ui", "element_invoked", result.accepted,
                result.message, data);
        if (!result.completionKnown) {
            return DesktopAutomationResult.outcomeUnknown(result.message, false, data);
        }
        return result.accepted
                ? DesktopAutomationResult.success(result.message, data)
                : DesktopAutomationResult.failure(
                        DesktopAutomationErrorCode.ACTION_FAILED,
                        result.message, true, data);
    }

    private JSONObject observeCondition(
            final String condition,
            final JSONObject args) throws JSONException {
        if (AutomationGraphicsObservation.supports(condition)) return AutomationGraphicsObservation.observe(condition, args);
        final JSONObject observation = new JSONObject()
                .put("condition", condition);
        switch (condition) {
            case "input_ready": {
                final int expected = requiredInt(args, "displayId");
                final int ready = MagicDeskRuntime.readyInputDisplayId();
                final boolean transitioning = MagicDeskRuntime.inputTransitioning();
                final String error = MagicDeskRuntime.inputError();
                return observation.put("displayId", ready)
                        .put("transitioning", transitioning)
                        .put("error", error)
                        .put("matched", ready == expected && !transitioning && error.isEmpty());
            }
            case "display_present":
            case "display_absent": {
                final int displayId = requiredInt(args, "displayId");
                final android.hardware.display.DisplayManager manager =
                        mContext.getSystemService(android.hardware.display.DisplayManager.class);
                if (manager == null) { return observation.put("matched", false); }
                final boolean present = manager.getDisplay(displayId) != null;
                return observation.put("displayId", displayId).put("present", present)
                        .put("matched", "display_present".equals(condition) == present);
            }
            case "desktop_active": {
                if (args.has("displayId") ? BuiltInWindowRegistry.composed(requiredInt(args, "displayId"), null) != null
                        : !BuiltInWindowRegistry.composedWorkspaces().isEmpty())
                    return observation.put("matched", true).put("transitioning", false).put("engine", "magicdesk");
                final java.util.List<DesktopSessionSnapshot> sessions = args.has("displayId")
                        ? java.util.List.of(DesktopRuntimeBridge.getSessionSnapshot(requiredInt(args, "displayId")))
                        : DesktopRuntimeBridge.getWorkspaces();
                final boolean transitioning = DesktopOperations.isSessionTransitionInProgress();
                return observation.put("transitioning", transitioning)
                        .put("matched", !transitioning
                                && sessions.stream().anyMatch(DesktopSessionSnapshot::hasHost));
            }
            case "desktop_inactive": {
                final boolean present = args.has("displayId")
                        ? DesktopEngine.has(requiredInt(args, "displayId"))
                        : !DesktopEngine.workspaceIds().isEmpty();
                final boolean transitioning = DesktopOperations.isSessionTransitionInProgress();
                return observation.put("transitioning", transitioning)
                        .put("matched", !present && !transitioning);
            }
            case "task_present":
            case "task_absent":
            case "task_windowing_mode":
            case "task_focused":
            case "task_bounds": {
                final TaskRepository.Snapshot snapshot =
                        observedWaitTasks(args, observation);
                return observeTaskCondition(condition, args, snapshot, observation);
            }
            case "app_ready":
            case "app_crashed":
            case "app_not_responding": {
                final int taskId = requiredInt(args, "taskId");
                final TaskRepository.Snapshot snapshot =
                        observedWaitTasks(args, observation);
                if (snapshot == null) {
                    return observation.put("matched", false).put("taskId", taskId);
                }
                final TaskRepository.TaskEntry task =
                        findTask(snapshot, taskId);
                final DesktopWindowObservation windows =
                        DesktopWindowObservation.capture();
                final DesktopWindowObservation.TaskHealth health =
                        windows.health(AutomationWorkspaces.client(task));
                final DesktopProcessHealthRegistry.Failure failure =
                        task == null
                                ? DesktopProcessHealthRegistry.find(taskId, waitDisplayId(args))
                                : health.failure;
                final boolean matched;
                if ("app_ready".equals(condition)) {
                    matched = windows.available() && health.ready;
                } else if ("app_crashed".equals(condition)) {
                    matched = health.crashed
                            || (failure != null && failure.crashed());
                } else {
                    matched = health.notResponding
                            || (failure != null
                                    && failure.notResponding());
                }
                observation.put("matched", matched)
                        .put("taskId", taskId)
                        .put("windowStateAvailable", windows.available())
                        .put("health", health.toJson());
                if (failure != null && health.failure == null) {
                    observation.put("lastFailure", failure.toJson());
                }
                return observation;
            }
            case "system_dialog_visible": {
                final Integer taskId = args.has("taskId")
                        ? Integer.valueOf(requiredInt(args, "taskId")) : null;
                final String packageName = optionalString(
                        args, "package", "");
                final TaskRepository.Snapshot snapshot =
                        observedWaitTasks(args, observation);
                if (snapshot == null) {
                    return observation.put("matched", false);
                }
                final Integer displayId = waitDisplayId(args);
                final DesktopWindowObservation windows =
                        DesktopWindowObservation.capture();
                return observation
                        .put("matched", windows.available()
                                && windows.hasBlockingSystemDialog(
                                        displayId,
                                        taskId,
                                        packageName,
                                        snapshot))
                        .put("displayId", displayId == null ? JSONObject.NULL : displayId)
                        .put("windowState", windows.toJson());
            }
            case "pointer_ready": {
                final int inputDisplayId = MagicDeskRuntime.inputDisplayId();
                final int displayId = AutomationJsonArguments.optionalInt(args, "displayId", inputDisplayId);
                return observation.put("displayId", displayId).put("matched",
                        MagicDeskRuntime.isPointerTransportReady(displayId));
            }
            case "taskbar_visible":
            case "wallpaper_rendered":
            case "ui_visible": {
                final String element = switch (condition) {
                    case "taskbar_visible" -> "taskbar";
                    case "wallpaper_rendered" -> "wallpaper";
                    default -> requiredString(args, "element").toLowerCase(Locale.ROOT);
                };
                final boolean expected = condition.equals("wallpaper_rendered") || args.optBoolean("visible", true);
                observation.put("element", element);
                if ("touchpad".equals(element) || "control_panel".equals(element)) {
                    if (args.has("displayId") && requiredInt(args, "displayId") != Display.DEFAULT_DISPLAY)
                        throw new IllegalArgumentException(element + " is observed on the phone display");
                    final boolean visible = "touchpad".equals(element)
                            ? PhoneTouchpadController.isVisible() : ControlActivity.isControlPanelVisible();
                    return visibilityObservation(observation, Display.DEFAULT_DISPLAY, visible, expected);
                }
                final int displayId = optionalDisplayId(args);
                final var part = DesktopUiSnapshot.Element.valueOf(element.toUpperCase(Locale.ROOT));
                return visibilityObservation(observation, displayId,
                        DesktopRuntimeBridge.automationUiVisible(displayId, part), expected);
            }
            case "ui_element_state": {
                final int displayId = optionalDisplayId(args);
                final String elementId = requiredString(args, "elementId");
                final DesktopAutomationUiRegistry.Snapshot ui =
                        DesktopRuntimeBridge.getAutomationUiElements(
                                displayId, elementId, true);
                final JSONObject element = ui.find(elementId);
                final boolean expectedVisible =
                        args.optBoolean("visible", true);
                final boolean actualVisible = element != null
                        && element.optBoolean("visible", false);
                boolean matched = ui.available
                        && actualVisible == expectedVisible;
                if (args.has("enabled")) {
                    matched = matched && element != null
                            && element.optBoolean("enabled")
                                    == args.optBoolean("enabled");
                }
                if (args.has("focused")) {
                    matched = matched && element != null
                            && element.optBoolean("focused")
                                    == args.optBoolean("focused");
                }
                if (args.has("selected")) {
                    matched = matched && element != null
                            && element.optBoolean("selected")
                                    == args.optBoolean("selected");
                }
                return observation
                        .put("matched", matched)
                        .put("displayId", displayId)
                        .put("elementId", elementId)
                        .put("uiAvailable", ui.available)
                        .put("found", element != null)
                        .put("expectedVisible", expectedVisible)
                        .put("element", element == null
                                ? JSONObject.NULL : element);
            }
            case "popup_state": {
                final int displayId = optionalDisplayId(args);
                final DesktopUiSnapshot ui = DesktopRuntimeBridge
                        .getAutomationUiSnapshot(displayId);
                final boolean expectedVisible =
                        args.optBoolean("visible", true);
                final String expectedTitle = optionalString(
                        args, "popupTitle", "");
                visibilityObservation(observation, displayId, ui.available ? ui.popupVisible : null, expectedVisible);
                if (expectedVisible && !expectedTitle.isEmpty() && !expectedTitle.equals(ui.popupTitle))
                    observation.put("matched", false);
                return observation
                        .put("expectedTitle", expectedTitle)
                        .put("title", ui.available ? ui.popupTitle : JSONObject.NULL)
                        .put("bounds", ui.available ? rectJson(ui.popupBounds) : JSONObject.NULL);
            }
            case "self_test_finished": {
                final long runId = requiredLong(args, "runId");
                if (runId <= 0L) {
                    throw new IllegalArgumentException(
                            "runId must be positive");
                }
                final DesktopSelfTestRunState.Snapshot snapshot =
                        DesktopSelfTestRunState.snapshot();
                final JSONObject saved = snapshot.runId == runId ? null
                        : DesktopSelfTestResult.readSavedResult(mContext, false);
                return selfTestCompletion(runId, snapshot, saved);
            }
            default:
                throw new IllegalArgumentException("unknown wait condition");
        }
    }

    static JSONObject visibilityObservation(JSONObject observation, int displayId, Boolean visible,
            boolean expected) throws JSONException {
        return observation.put("displayId", displayId).put("uiAvailable", visible != null)
                .put("expectedVisible", expected).put("visible", visible == null ? JSONObject.NULL : visible)
                .put("matched", visible != null && visible == expected);
    }

    static JSONObject selfTestCompletion(final long runId,
            final DesktopSelfTestRunState.Snapshot snapshot, final JSONObject saved)
            throws JSONException {
        if (snapshot.runId == runId) {
            return snapshot.toJson().put("expectedRunId", runId)
                    .put("matched", snapshot.terminal()).put("runKnown", true)
                    .put("source", "current_run");
        }
        if (saved != null && saved.optBoolean("available") && saved.optLong("runId") == runId) {
            return new JSONObject().put("expectedRunId", runId).put("runId", runId)
                    .put("matched", true).put("runKnown", true).put("source", "saved_result")
                    .put("state", "completed").put("active", false)
                    .put("outcome", saved.getString("outcome"))
                    .put("buildId", saved.getString("buildId"));
        }
        return new JSONObject().put("expectedRunId", runId).put("matched", false)
                .put("runKnown", false).put("currentRunId", snapshot.runId);
    }

    private static TaskRepository.Snapshot observedWaitTasks(
            final JSONObject args, final JSONObject observation)
            throws JSONException {
        final String condition = requiredString(args, "condition");
        final Integer displayId = waitDisplayId(args);
        var frame = args.has("taskId") ? AutomationWorkspaces.frame(requiredInt(args, "taskId")) : null;
        if (frame != null) {
            observation.put("taskObservationAvailable", true).put("taskObservationState", "available")
                    .put("taskObservationSource", "published").put("taskObservationScope", "window")
                    .put("taskObservationRecheck", false);
            return filterWaitTasks(new TaskRepository.Snapshot(java.util.List.of(frame.task()), true, ""), displayId);
        }
        final java.util.Map<Integer, TaskRepository.TaskEntry> observed = new java.util.LinkedHashMap<>();
        boolean available = false;
        boolean unknownWorkspace = false;
        final var workspaceIds = DesktopRuntimeBridge.workspaceDisplayIds();
        final boolean selectedWorkspace = displayId != null && workspaceIds.contains(displayId);
        for (final int id : workspaceIds) {
            if (selectedWorkspace && id != displayId) { continue; }
            final TaskRepository.Snapshot raw = MagicDeskRuntime.observedTaskSnapshot(id);
            unknownWorkspace |= raw == null || !raw.available;
            final TaskRepository.Snapshot source = selectObservedTasks(
                    raw, id, displayId);
            if (source != null && source.available) {
                available = true;
                for (final TaskRepository.TaskEntry task : source.tasks) { observed.put(task.taskId, task); }
            }
        }
        TaskRepository.Snapshot snapshot = available
                ? new TaskRepository.Snapshot(new ArrayList<>(observed.values()), true, "") : null;
        final boolean unresolved = displayId == null && unknownWorkspace
                && !"task_absent".equals(condition)
                && (!args.has("taskId") || !observed.containsKey(requiredInt(args, "taskId")));
        if (unresolved) { snapshot = null; }
        final boolean published = selectedWorkspace || unresolved || available && (displayId != null
                || !"task_absent".equals(condition) && (args.has("taskId")
                        ? observed.containsKey(requiredInt(args, "taskId"))
                        : "system_dialog_visible".equals(condition)));
        if (!published) {
            // An explicit bounded wait still covers inactive sessions and other displays.
            // In particular, only a global query can establish global task absence.
            snapshot = filterWaitTasks(TaskRepository.loadAllNow(), displayId);
        }
        observation.put("taskObservationAvailable", snapshot != null)
                .put("taskObservationState", snapshot == null ? "unknown" : "available")
                .put("taskObservationSource", published ? "published" : "fresh")
                .put("taskObservationRecheck", !published)
                .put("taskObservationScope", displayId != null ? "display"
                        : published ? "desktop_workspaces_and_phone" : "global");
        if (displayId != null) {
            observation.put("requestedDisplayId", displayId.intValue());
        }
        return snapshot;
    }

    private static Integer waitDisplayId(final JSONObject args) {
        if (!args.has("displayId")) return null;
        final int id = requiredInt(args, "displayId");
        if (id < 0) throw new IllegalArgumentException("displayId must be nonnegative");
        return id;
    }

    static TaskRepository.Snapshot selectObservedTasks(
            final TaskRepository.Snapshot snapshot, final int activeDisplayId,
            final Integer displayId) {
        if (activeDisplayId < 0 || snapshot == null || !snapshot.available
                || (displayId != null && displayId.intValue() != activeDisplayId
                        && displayId.intValue() != Display.DEFAULT_DISPLAY)) {
            return null;
        }
        return filterWaitTasks(snapshot, displayId);
    }

    private static TaskRepository.Snapshot filterWaitTasks(
            final TaskRepository.Snapshot snapshot, final Integer displayId) {
        if (snapshot == null || !snapshot.available) {
            return null;
        }
        final List<TaskRepository.TaskEntry> tasks = new ArrayList<>();
        for (final List<TaskRepository.TaskEntry> source :
                java.util.Arrays.asList(snapshot.tasks, snapshot.phoneTasks)) {
            for (final TaskRepository.TaskEntry task : source) {
                if (displayId == null || task.displayId == displayId.intValue()) {
                    tasks.add(task);
                }
            }
        }
        return new TaskRepository.Snapshot(tasks, true, "");
    }

    static JSONObject observeTaskCondition(
            final String condition, final JSONObject args,
            final TaskRepository.Snapshot snapshot, final JSONObject observation)
            throws JSONException {
        final TaskRepository.TaskEntry task = findTask(snapshot, requiredInt(args, "taskId"));
        boolean matched = task != null;
        if ("task_absent".equals(condition)) {
            matched = snapshot != null && snapshot.available && task == null;
        } else if ("task_windowing_mode".equals(condition)) {
            matched = task != null && DesktopLaunchMode.matchesWindowingMode(
                    requiredString(args, "mode"), task.windowingMode);
        } else if ("task_focused".equals(condition)) {
            matched = task != null && task.active;
        } else if ("task_bounds".equals(condition)) {
            final Rect expected = readExplicitBounds(requiredObject(args, "bounds"));
            final int tolerance = Math.max(0, AutomationJsonArguments.optionalInt(args, "tolerance", 0));
            matched = task != null && TaskWindowGeometry.boundsMatch(task.bounds, expected, tolerance);
            observation.put("expectedBounds", rectJson(expected)).put("tolerance", tolerance);
        }
        observation.put("matched", matched);
        if (task != null) {
            observation.put("displayId", task.displayId)
                    .put("windowingMode", task.windowingMode)
                    .put("mode", DesktopLaunchMode.semanticWindowingMode(task.windowingMode))
                    .put("bounds", rectJson(task.bounds))
                    .put("visible", task.visible);
        }
        return observation;
    }

    private static TaskRepository.TaskEntry findActionTask(final int taskId) throws IOException {
        final TaskRepository.Snapshot snapshot = TaskRepository.loadAllNow();
        if (!snapshot.available) throw new IOException("Task inventory unavailable: " + snapshot.error);
        return findTask(snapshot, taskId);
    }

    private static TaskRepository.TaskEntry findTask(
            final TaskRepository.Snapshot snapshot, final int taskId) {
        if (snapshot == null || !snapshot.available) {
            return null;
        }
        for (final TaskRepository.TaskEntry task : snapshot.tasks) {
            if (task.taskId == taskId) {
                return task;
            }
        }
        return null;
    }

    private static Rect readExplicitBounds(final JSONObject json) {
        final Rect bounds = new Rect(
                requiredInt(json, "left"),
                requiredInt(json, "top"),
                requiredInt(json, "right"),
                requiredInt(json, "bottom"));
        if (!TaskRepository.hasExplicitBounds(bounds)) {
            throw new IllegalArgumentException("invalid bounds");
        }
        return bounds;
    }

    private static JSONObject rectJson(final Rect bounds)
            throws JSONException {
        return new JSONObject()
                .put("left", bounds.left)
                .put("top", bounds.top)
                .put("right", bounds.right)
                .put("bottom", bounds.bottom);
    }

    private DesktopAutomationResult awaitTaskAction(
            final TaskAction action) throws InterruptedException {
        final CountDownLatch completed = new CountDownLatch(1);
        final TaskRepository.ActionResult[] result =
                new TaskRepository.ActionResult[1];
        action.run(value -> {
            result[0] = value;
            completed.countDown();
        });
        final DesktopAutomationResult pending = AutomationCallbackWait.await(completed,
                ACTION_TIMEOUT_MILLIS, "task action", false, null);
        if (pending != null) return pending;
        if (result[0] == null) {
            return DesktopAutomationResult.failure(
                    DesktopAutomationErrorCode.ACTION_FAILED,
                    "task action returned no result", true);
        }
        return result[0].success
                ? DesktopAutomationResult.success(
                        result[0].message, new JSONObject())
                : DesktopAutomationResult.failure(result[0].message);
    }

    private static DesktopAutomationResult taskNotFound(final int taskId) {
        try {
            return DesktopAutomationResult.failure(
                    DesktopAutomationErrorCode.TASK_NOT_FOUND,
                    "task not found", false,
                    new JSONObject().put("taskId", taskId));
        } catch (JSONException ignored) {
            return DesktopAutomationResult.failure(
                    DesktopAutomationErrorCode.TASK_NOT_FOUND,
                    "task not found", false);
        }
    }

    private DesktopAutomationResult simpleRuntimeAction(
            final boolean success, final String message) {
        return success
                ? DesktopAutomationResult.success(message, new JSONObject())
                : DesktopAutomationResult.failure(
                        "desktop runtime is unavailable");
    }

    private DesktopAutomationResult record(
            final String operation,
            final DesktopAutomationResult result) {
        DesktopAutomationEventJournal.record(
                "action", operation, result.success, result.message);
        return result;
    }

    private int optionalDisplayId(final JSONObject args) {
        final int displayId = args.has("displayId")
                ? requiredInt(args, "displayId") : AutomationWorkspaces.single();
        if (displayId < Display.DEFAULT_DISPLAY) {
            throw new IllegalArgumentException(
                    "no active desktop display");
        }
        return displayId;
    }

    private static Rect readBounds(
            final JSONObject json,
            final int displayId) throws IOException {
        if (json == null) {
            return FloatingWindowController.getDefaultWindowBounds(displayId);
        }
        return readExplicitBounds(json);
    }


    private static String requiredString(
            final JSONObject object, final String key) {
        final String value = object == null
                ? "" : object.optString(key, "").trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return value;
    }

    private static String optionalString(
            final JSONObject object,
            final String key,
            final String defaultValue) {
        if (object == null || !object.has(key)) {
            return defaultValue;
        }
        final String value = object.optString(key, "").trim();
        return value.isEmpty() ? defaultValue : value;
    }

    private static JSONObject requiredObject(
            final JSONObject object, final String key) {
        final JSONObject value = object == null
                ? null : object.optJSONObject(key);
        if (value == null) {
            throw new IllegalArgumentException(key + " is required");
        }
        return value;
    }

    private interface TaskAction {
        void run(TaskRepository.ActionCallback callback);
    }
}
