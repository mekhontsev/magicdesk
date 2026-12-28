package io.github.mekhontsev.magicdesk;

import android.app.NotificationManager;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

public final class CompatibilityDiagnostics {
    private static final String TAG = "MagicDeskDiagnostics";
    private static final Object LOCK = new Object();
    private static final String PREFS = "compatibility_diagnostics";
    private static final String PREF_EVENT_BUILD = "event_build";
    private static final String EVENT_FILE = "compatibility-events.log";
    private static final long MAX_EVENT_FILE_BYTES = 128 * 1024;
    private static final int MAX_EVENT_DETAIL_CHARS = 2_000;
    private static final int MAX_PROCESS_FAILURE_CHARS = 16_000;
    private static final int MAX_REPORTED_PROCESS_FAILURES = 8;
    private static final int MAX_REPORTED_EVENT_CHARS = 64_000;
    private static final int MAX_LOGCAT_CHARS = 48_000;
    private static final int MAX_AUTOMATION_EVENT_COUNT = 64;
    private static final int MAX_AUTOMATION_EVENT_CHARS = 24_000;
    private static final int MAX_RECORDED_EVENT_SIGNATURES = 256;
    private static final int MAX_REPORTED_APP_PRESENTATION_PROFILES = 100;
    private static volatile Context sApplicationContext;
    private static final Set<String> RECORDED_EVENT_SIGNATURES =
            new LinkedHashSet<>();

    private CompatibilityDiagnostics() {
    }

    static void initialize(final Context context) {
        if (context == null) {
            return;
        }
        sApplicationContext = context.getApplicationContext();
        clearEventsAfterAppUpdate(sApplicationContext);
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        if (previous instanceof CrashHandler) {
            return;
        }
        Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(previous));
    }

    public static void record(final String code, final String userMessage,
            final String technicalDetail) {
        record(code, userMessage, technicalDetail, null);
    }

    public static void record(final String code, final String userMessage,
            final String technicalDetail, final Throwable error) {
        record(code, userMessage, technicalDetail, error, MAX_EVENT_DETAIL_CHARS);
    }

    static void recordProcessFailure(final DesktopProcessFailureEvent failure) {
        final Context context = sApplicationContext;
        if (context == null) return;
        String version = "unavailable";
        try {
            // Do not resolve a different profile's package as the current user's installation.
            Context userContext = AppProfile.current(context).owns(failure.userId)
                    ? context : FrameworkUserApi.contextForUser(context, failure.userId);
            PackageInfo info = userContext.getPackageManager().getPackageInfo(
                    failure.packageName(), 0);
            version = info.versionName + " (" + info.getLongVersionCode() + ")";
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            // Missing package metadata must not discard the crash itself.
        }
        record(DesktopProcessFailure.code(failure.type), DesktopProcessFailure.message(failure.type),
                failure.technicalDetail(version), null, MAX_PROCESS_FAILURE_CHARS);
    }

    static void recordSystemOperationFailure(final String code, final String userMessage,
            final String detail, final Throwable error) {
        record(code, userMessage, detail, error, 12_000);
    }

    private static void record(final String code, final String userMessage,
            final String technicalDetail, final Throwable error, final int detailLimit) {
        final Context context = sApplicationContext;
        if (context == null) {
            return;
        }
        final String cleanedCode = cleanSingleLine(code, 80);
        final String cleanedMessage = cleanSingleLine(userMessage, 400);
        final String cleanedDetail = cleanMultiline(
                technicalDetail, detailLimit);
        final String failure = error == null ? "" : formatFailure(error);
        final String signature = cleanedCode
                + '\n' + cleanedMessage
                + '\n' + cleanedDetail
                + '\n' + failure;

        synchronized (LOCK) {
            if (isDuplicate(signature)) {
                return;
            }
            final StringBuilder entry = new StringBuilder();
            entry.append(utcNow())
                    .append(" | ")
                    .append(cleanedCode)
                    .append(" | ")
                    .append(cleanedMessage);
            if (!TextUtils.isEmpty(cleanedDetail)) {
                entry.append(" | ").append(cleanedDetail);
            }
            if (error != null) {
                entry.append(" | ").append(failure);
            }
            entry.append('\n');
            final File file = new File(context.getFilesDir(), EVENT_FILE);
            boolean append = file.length() <= MAX_EVENT_FILE_BYTES;
            if (!append) {
                final File previousFile =
                        new File(context.getFilesDir(), EVENT_FILE + ".previous");
                try {
                    Files.move(file.toPath(), previousFile.toPath(),
                            StandardCopyOption.REPLACE_EXISTING);
                    append = true;
                } catch (IOException ignored) {
                    // A failed rotation must not grow the current log without a bound.
                }
            }
            try (OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(file, append), StandardCharsets.UTF_8)) {
                writer.write(entry.toString());
            } catch (IOException ignored) {
                // Diagnostics must never become a second failure path.
            }
        }
    }

    static boolean isDuplicate(final String signature) {
        if (!RECORDED_EVENT_SIGNATURES.add(signature)) {
            return true;
        }
        if (RECORDED_EVENT_SIGNATURES.size()
                > MAX_RECORDED_EVENT_SIGNATURES) {
            final Iterator<String> oldest =
                    RECORDED_EVENT_SIGNATURES.iterator();
            oldest.next();
            oldest.remove();
        }
        return false;
    }

    static String section(Context context, String section) {
        var report = new StringBuilder();
        switch (section) {
            case "displays" -> appendDisplays(report, context);
            case "input" -> appendInputDevices(report);
            case "graphics" -> GraphicalDiagnostics.appendReport(report, context);
            case "capture" -> CaptureDiagnostics.appendReport(report, context);
            case "events" -> appendEvents(report, context);
            default -> throw new IllegalArgumentException("Unknown diagnostic section");
        }
        return report.toString();
    }

    static DiagnosticsReport buildReport(final Context context) {
        return buildReport(context, false);
    }

    static DiagnosticsReport buildLocalReport(final Context context) {
        return buildReport(context, true);
    }

    private static DiagnosticsReport buildReport(final Context context, boolean includeApplicationDiagnostics) {
        final Context appContext = context.getApplicationContext();
        final DesktopInputReportSnapshot inputSnapshot =
                DesktopInputReportSnapshot.capture();
        final DeviceSetupManager.Audit audit =
                DeviceSetupManager.audit(appContext);
        final CompatibilitySnapshot snapshot =
                CompatibilitySnapshot.capture(appContext, audit);
        final Instant generatedAt = Instant.ofEpochMilli(System.currentTimeMillis());
        final StringBuilder report = new StringBuilder(24_000);
        report.append("# MagicDesk compatibility report\n\n")
                .append("Report format: ")
                .append(CompatibilitySnapshot.SCHEMA_VERSION).append('\n')
                .append("Generated UTC: ").append(generatedAt).append('\n')
                .append("App: ").append(BuildConfig.VERSION_NAME)
                .append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
                .append("Package: ").append(appContext.getPackageName()).append('\n')
                .append('\n');

        appendDevice(report);
        appendCompatibility(
                report, appContext, audit, inputSnapshot, snapshot);
        snapshot.appendSelection(report);
        appendShellProbe(report, audit);
        CaptureDiagnostics.appendReport(report, appContext);
        GraphicalDiagnostics.appendReport(report, appContext);
        if (includeApplicationDiagnostics) HostedLaunchDiagnostics.appendLocalReport(report);
        DesktopSelfTestResult.appendLastResult(report, appContext);
        snapshot.onboarding.appendReport(report);
        snapshot.windowTransitions.appendReport(report);
        WindowTransitionHealthDiagnostics.appendReport(report, appContext);
        DesktopTaskConfigurationReport.append(report, inputSnapshot);
        appendDisplays(report, appContext);
        appendInputDevices(report);
        VendorDiscoveryReport.appendSaved(report, appContext.getFilesDir());
        report.append(AndroidActivityCompatibilityHistory.report());
        appendAutomationEvents(report);
        appendEvents(report, appContext);
        appendMagicDeskLogcat(report);
        report.append("\n## Machine-readable summary\n```json\n")
                .append(snapshot.machineReadableJson())
                .append("\n```\n");
        report.append("\n## Privacy note\n")
                .append("This report does not collect notification contents, user files, ")
                .append("or the installed-app list. It includes package names, versions, ")
                .append("task/display identifiers, numeric window/surface/input geometry, bounded application crash messages/stacks, ")
                .append("and time-bounded Android role-service logs after HOME failures. ")
                .append("Messages supplied by applications may contain private data; ")
                .append("review the report before sharing.\n");
        return new DiagnosticsReport(report.toString(), Build.BRAND, Build.MODEL,
                BuildConfig.VERSION_NAME, generatedAt);
    }

    static void clearEvents(final Context context) {
        HostedLaunchDiagnostics.clear();
        synchronized (LOCK) {
            RECORDED_EVENT_SIGNATURES.clear();
            new File(context.getFilesDir(), EVENT_FILE).delete();
            new File(context.getFilesDir(), EVENT_FILE + ".previous").delete();
        }
    }

    private static void clearEventsAfterAppUpdate(final Context context) {
        final String build = BuildConfig.VERSION_NAME
                + ':' + BuildConfig.VERSION_CODE;
        final SharedPreferences preferences = context.getSharedPreferences(
                PREFS, Context.MODE_PRIVATE);
        if (build.equals(preferences.getString(PREF_EVENT_BUILD, null))) {
            return;
        }
        clearEvents(context);
        if (!preferences.edit()
                .putString(PREF_EVENT_BUILD, build)
                .commit()) {
            Log.w(TAG, "could not persist compatibility event build");
        }
    }

    private static void appendDevice(final StringBuilder report) {
        report.append("## Device\n")
                .append("Manufacturer: ").append(Build.MANUFACTURER).append('\n')
                .append("Brand: ").append(Build.BRAND).append('\n')
                .append("Model: ").append(Build.MODEL).append('\n')
                .append("Device: ").append(Build.DEVICE).append('\n')
                .append("Product: ").append(Build.PRODUCT).append('\n')
                .append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
                .append("Security patch: ").append(Build.VERSION.SECURITY_PATCH).append('\n')
                .append("Build ID: ").append(Build.DISPLAY).append('\n')
                .append("Incremental: ").append(Build.VERSION.INCREMENTAL).append('\n')
                .append("Fingerprint: ").append(Build.FINGERPRINT).append('\n')
                .append("ABIs: ").append(String.join(", ", Build.SUPPORTED_ABIS)).append("\n\n");
    }

    private static void appendCompatibility(final StringBuilder report,
            final Context context,
            final DeviceSetupManager.Audit audit,
            final DesktopInputReportSnapshot inputSnapshot,
            final CompatibilitySnapshot snapshot) {
        final SessionProfile profile = SessionProfile.load(context);
        report.append("## Runtime profile\n")
                .append("Platform driver: ")
                .append(audit.platform.name())
                .append(" (").append(audit.platform.id()).append(")\n")
                .append("Platform selection: ")
                .append(PlatformDrivers.selectionDetail()).append('\n')
                .append("Windowing policy: focusVerification=shared")
                .append(", secondaryDisplayDefault=system-desktop-aware")
                .append('\n')
                .append("Secondary display windowing: ")
                .append(SecondaryDisplayWindowing.diagnostics()).append('\n')
                .append("Framework windowing profile: ")
                .append(FrameworkWindowingCompat.overrideDetail()).append('\n')
                .append("Framework runtime: ")
                .append(frameworkRuntimeDetail()).append('\n')
                .append("Privileged runtime: ")
                .append(ShellAccess.statusLabel()).append('\n')
                .append("Privilege startup: backend=").append(ShellBackend.active())
                .append(", configuredBackend=").append(ShellBackend.configured(context))
                .append(", ").append(shellLauncherDetail(ShellBackend.active(), IntegrationPackage.SHIZUKU.selected()))
                .append('\n')
                .append("Runtime limits: active=").append(RuntimeLimits.active())
                .append(", configured=").append(RuntimeLimits.configured(context)).append('\n')
                .append("Display target: ").append(profile.displayWireName()).append('\n')
                .append("Desktop workspaces: ").append(DesktopRuntimeBridge.workspaceTargets()).append('\n')
                .append("Desktop task observers: ").append(desktopTaskRuntimeDetail()).append('\n')
                .append("System provisioning: ")
                .append(audit.keepWindowSettings ? "using current Android window settings"
                        : audit.configurationReady ? "ready" : "incomplete").append('\n')
                .append("Reboot pending: ").append(audit.rebootRequired).append('\n')
                .append("Phone rotation: auto=")
                .append(Settings.System.getInt(
                        context.getContentResolver(),
                        Settings.System.ACCELEROMETER_ROTATION,
                        -1))
                .append(", user=")
                .append(Settings.System.getInt(
                        context.getContentResolver(),
                        Settings.System.USER_ROTATION,
                        -1))
                .append('\n')
                .append("Internal display desktop: ")
                .append(InternalDisplayDesktopConfig.capture(context).detail)
                .append("\n\n")
                .append("## Capability checks\n");
        appendCheck(report, "PLATFORM-001", audit.compatibleDevice,
                "Managed Desktop platform baseline (Android 15 or newer)",
                audit.platform.name() + "; "
                        + audit.manufacturer + " " + audit.model);
        appendCheck(report, "PROFILE-001",
                audit.firmwareSupport
                        != PlatformSupportLevel.UNVERIFIED,
                "Firmware compatibility profile",
                audit.firmwareProfile == null
                        ? "unverified exact firmware; capability probing is required"
                        : audit.firmwareProfile.supportDetail());
        final boolean shellReady = audit.shellReady;
        appendCheck(report, "SHELL-001",
                shellReady,
                "Privileged command service",
                shellReady
                        ? "backend=" + audit.shellState.backend
                                + (audit.shellState.version >= 0 ? ", launcherApi=" + audit.shellState.version : "")
                                + ", service uid=" + audit.shellState.uid
                        : audit.runtimeError);
        appendWindowSetting(report, "WM-FREEFORM-001", "Freeform support setting",
                audit.freeformValue, audit.keepWindowSettings);
        appendWindowSetting(report, "WM-RESIZE-001", "Force resizable activities setting",
                audit.resizableValue, audit.keepWindowSettings);
        report.append("System desktop mode on external displays: ");
        try {
            report.append(SystemDesktopModeSetting.read(context) ? "enabled" : "disabled");
        } catch (IOException error) {
            report.append("unavailable: ").append(error.getMessage());
        }
        report.append("; optional, reconnect display after changes; Android restart may be needed\n");
        report.append("Android child process monitoring: ");
        try {
            report.append(SystemChildProcessSetting.readDisabled(context) ? "disabled" : "enabled");
        } catch (IOException error) {
            report.append("unavailable: ").append(cleanSingleLine(error.getMessage(), 240));
        }
        report.append("; system-wide, independent of Desktop and memory-pressure kills\n");
        if (audit.platform.windowing().restrictionsPropertyKey() != null
                || audit.platform.windowing()
                        .roundedCornersPropertyKey() != null) {
            appendCheck(report, "WM-ELIGIBILITY-001",
                    audit.restrictionsDisabled,
                    "Desktop-mode device restriction property",
                    optionalWindowingPropertyValue(audit.restrictionsValue));
            appendCheck(report, "WM-CORNERS-001",
                    audit.roundedCornersDisabled,
                    "Desktop rounded-corner property",
                    optionalWindowingPropertyValue(audit.roundedCornersValue));
        }
        final NotificationManager notifications =
                context.getSystemService(NotificationManager.class);
        final boolean listenerGranted = notifications != null
                && notifications.isNotificationListenerAccessGranted(
                        DesktopNotificationListenerService.getComponentName(context));
        appendCheck(report, "NOTIFICATIONS-001", listenerGranted,
                "Notification-listener access",
                listenerGranted ? "granted" : "optional permission not granted");
        final DesktopNotificationListenerService.Snapshot notificationSnapshot =
                DesktopNotificationListenerService.getSnapshot();
        appendCheck(report, "NOTIFICATIONS-005", notificationSnapshot.connected,
                "Notification-listener binding",
                notificationSnapshot.connected ? "connected"
                        : TextUtils.isEmpty(notificationSnapshot.connectionIssueCode)
                                ? "not connected"
                                : notificationSnapshot.connectionIssueCode);
        appendCheck(report, "DESKTOP-SHELL-001",
                audit.desktopShell.mode() == FrameworkDesktopShellApi.Mode.NATIVE,
                "System desktop shell", switch (audit.desktopShell.mode()) {
                    case NATIVE -> "advertised by WMShell; window compatibility requires device verification";
                    case BASIC -> "limited: WMShell advertises no desktopmode provider; freeform fallback only";
                    case UNKNOWN -> "unknown: WMShell desktop support could not be verified";
                });
        appendTransitionBackend(report, RuntimeCapabilities.allowsDesktop(Build.VERSION.SDK_INT),
                shellReady, audit.configurationReady, audit.desktopShell);
        final RoleManager roleManager = context.getSystemService(
                RoleManager.class);
        final boolean homeRoleAvailable = roleManager != null
                && roleManager.isRoleAvailable(RoleManager.ROLE_HOME);
        final DesktopHomeRoleLease.State homeLease =
                DesktopHomeRoleLease.snapshot();
        appendCheck(report, "HOME-ROLE-001",
                homeRoleAvailable,
                "Android Home role",
                (homeRoleAvailable ? "available" : "unavailable (optional)")
                        + (homeLease == null
                                ? "; lease=inactive"
                                : "; lease=" + homeLease.phase
                                        + ", homeRole=" + homeLease.homeRole
                                        + ", workspaceDisplays=" + homeLease.targets.stream()
                                                .map(target -> target.workspaceDisplayId).toList()
                                        + ", previous="
                                        + describeHomeSelection(
                                                homeLease.previousHome)));
        final PhoneTaskNormalizationDiagnostics.Snapshot phoneTasks =
                PhoneTaskNormalizationDiagnostics.snapshot();
        report.append("Phone task normalization: ")
                .append(phoneTasks.reportLine())
                .append('\n');
        report.append("Task activity mode guard: ")
                .append(TaskActivityModeDiagnostics
                        .snapshot().reportLine())
                .append('\n');
        final MagicDeskSettings.Values settings = MagicDeskSettings.load();
        final DesktopCompatibilityPolicy requestedCompatibility = settings.compatibilityPolicy(
                audit.platform.features());
        report.append("Compatibility defaults: ")
                .append(audit.platform.features().compatibilityDefaults).append('\n')
                .append("Compatibility overrides: ").append(settings.compatibility).append('\n')
                .append("Compatibility next session: ").append(requestedCompatibility).append('\n')
                .append("Compatibility active session: ")
                .append(homeLease == null ? "inactive" : homeLease.compatibility).append('\n');
        final int inputDisplay = inputSnapshot.runtime.displayId;
        final boolean desktopInput = inputDisplay >= 0 && DesktopRuntimeBridge.hasWorkspace(inputDisplay);
        appendShortcutCheck(report, inputDisplay, desktopInput,
                desktopInput && MagicDeskRuntime.isFullKeyboardShortcutMode());
        inputSnapshot.appendReport(report);
        report.append("MagicDesk settings: taskbarAutoHide=")
                .append(settings.taskbarAutoHide)
                .append(", openTouchpadAutomatically=")
                .append(settings.openTouchpadAutomatically)
                .append(", keyboardOnAppDisplay=")
                .append(settings.keyboardOnAppDisplay)
                .append(", keepDesktopAwake=")
                .append(settings.keepDesktopAwake)
                .append(", keepScreenOn=").append(settings.keepScreenOn)
                .append(", phoneFullscreenByDefault=").append(settings.phoneFullscreenByDefault)
                .append(", requestHomeRole=").append(settings.requestHomeRole)
                .append(", disableAdaptiveBrightness=")
                .append(settings.disableAdaptiveBrightness)
                .append(", systemTheme=").append(settings.systemTheme)
                .append(", openItemsWithSingleClick=")
                .append(settings.openFilesWithSingleClick)
                .append('\n');
        appendApplicationPresentationProfiles(report);
        report.append("Desktop system theme: ").append(DesktopSystemTheme.diagnostics()).append('\n');
        report.append("Desktop built-in density: ").append(DesktopDisplayDensity.diagnostics()).append('\n');
        snapshot.appendIntegrations(report);
        report.append("Embedded Termux PTY: ")
                .append(TermuxPtyTransport.diagnostics(context))
                .append('\n');
        report.append("Desktop Entry Exec backends: ")
                .append(DesktopExecRunner.diagnostics(context))
                .append('\n');
        report.append("Desktop Entry Exec sessions: ")
                .append(DesktopExecSessionTracker.diagnostics())
                .append('\n');
        report.append("Desktop wake lock held: ")
                .append(MagicDeskRuntime
                        .isSessionWakeLockHeld())
                .append('\n');
        report.append("Linux audio: ").append(LinuxAudio.diagnostics()).append('\n');
        report.append("Linux graphics renderer (new sessions): ")
                .append(GraphicalPreferences.renderer(context).id).append('\n');
        report.append("Shroot video decoding (new sessions): ")
                .append(VideoDecoding.enabled(context) ? "automatic" : "Android hardware disabled").append('\n');
        report.append("Shroot GPU (new X11 sessions): ")
                .append(GraphicalPreferences.venus(context) ? "System Vulkan (Venus)" : "distribution profile")
                .append("\nLast Venus observation: ").append(VenusSession.observation(context)).append('\n');
        report.append("Clipboard runtime: ")
                .append(ClipboardDiagnostics.describe())
                .append('\n');
        final MagicDeskMcpRuntime.Snapshot mcp =
                MagicDeskMcpRuntime.snapshot();
        report.append("MCP automation: enabled=")
                .append(mcp.enabled)
                .append(", running=").append(mcp.running)
                .append(", localPermissions=").append(mcp.localAccess.names())
                .append(", networkPermissions=").append(mcp.networkAccess.names())
                .append(", networkEnabled=").append(mcp.networkEnabled)
                .append(", networkRunning=").append(mcp.networkRunning)
                .append(", networkEndpoint=").append(mcp.networkEndpoint)
                .append(", networkError=").append(cleanSingleLine(mcp.networkError, 240))
                .append(", endpoint=").append(mcp.endpoint)
                .append(", connections=").append(mcp.connections)
                .append(", requests=").append(mcp.requests)
                .append(", rejected=").append(mcp.rejected);
        if (!mcp.lastError.isEmpty()) {
            report.append(", error=")
                    .append(cleanSingleLine(mcp.lastError, 240));
        }
        report.append('\n');
        report.append("Android App Functions: available=")
                .append(android.os.Build.VERSION.SDK_INT >= 36
                        && context.getResources().getBoolean(
                                R.bool.app_functions_available))
                .append(", declared=")
                .append(MagicDeskAppFunctionCatalog.all().length)
                .append('\n');
        final boolean mouseBridgeExpected = inputSnapshot.runtime.pointerRelayRequired;
        final boolean mouseBridgeReady = inputSnapshot.runtime.pointerRelayReady;
        appendCheck(report, "INPUT-MOUSE-001",
                !mouseBridgeExpected || mouseBridgeReady,
                "Desktop virtual pointer transport",
                !mouseBridgeExpected ? "not required for the selected input target"
                        : mouseBridgeReady ? "running" : "not running");
        report.append("Shell command access: ")
                .append(ShellAccess.isReady()).append('\n');
        report.append("Console terminal backend: interactive PTY, TERM=xterm-256color, windows=")
                .append(ConsoleTerminalRegistry.windowCount())
                .append(", sessions=")
                .append(ConsoleTerminalRegistry.registeredCount())
                .append('\n');
        final ShellAccess.Snapshot shellSnapshot =
                ShellAccess.currentSnapshot();
        report.append("Shell execution environment: ")
                .append(shellSnapshot.isReady()
                        ? ShellExecutionEnvironment.diagnostics(
                                shellSnapshot.uid)
                        : "unavailable")
                .append('\n');
        appendPlatformDetails(
                report, context, audit.platform);
        report.append('\n');
    }

    static void appendShortcutCheck(StringBuilder report, int displayId, boolean desktopInput, boolean ready) {
        appendCheck(report, "SHORTCUTS-001", !desktopInput || ready, "Global keyboard shortcuts",
                desktopInput ? (ready ? "running" : "not running")
                        : displayId >= 0 ? "display control without Desktop" : "no input target");
    }

    static void appendTransitionBackend(StringBuilder report, boolean desktopAllowed,
            boolean shellReady, boolean configured, FrameworkDesktopShellApi protocol) {
        final String code = "NATIVE-DESKTOP-001";
        final String label = "Desktop task transition backend";
        if (!desktopAllowed || !shellReady || !configured) {
            appendCheck(report, code, false, label, !desktopAllowed ? "Desktop unavailable"
                    : !shellReady ? "Privileged runtime unavailable" : "Desktop setup incomplete");
        } else if (protocol.canEnterDesktop()) {
            appendCheck(report, code, true, label, "advertised: " + protocol.entryDescription());
        } else {
            report.append("INFO [").append(code).append("] ").append(label)
                    .append(": direct WindowContainerTransaction fallback; see framework runtime for availability\n");
        }
    }

    private static String describeHomeSelection(
            final AndroidHomeSelection selection) {
        if (selection == null
                || selection.availability
                        == AndroidHomeSelection.Availability.NONE) {
            return "none";
        }
        return (selection.componentName.isEmpty()
                        ? selection.packageName : selection.componentName)
                + ", activity=" + selection.availabilityName()
                + ", version=" + (selection.packageVersionCode < 0
                        ? "unknown" : selection.packageVersionCode);
    }

    static String desktopTaskRuntimeDetail() {
        return String.join("; ", DesktopRuntimeBridge.getWorkspaces().stream()
                .map(CompatibilityDiagnostics::desktopTaskRuntimeDetail).toList());
    }

    private static String desktopTaskRuntimeDetail(
            final DesktopSessionSnapshot session) {
        return "ready=" + MagicDeskRuntime.isTaskObserverReady(session.target() == null
                ? -1 : session.target().workspaceDisplayId)
                + ", hostDisplay=" + session.activeWorkspaceDisplayId()
                + ", hostTask=" + session.hostTaskId();
    }

    private static String frameworkRuntimeDetail() {
        if (!ShellAccess.isReady()) {
            return "shell unavailable; profile="
                    + FrameworkWindowingCompat.overrideDetail();
        }
        try {
            return ShellAccess.frameworkRuntimeDiagnostics();
        } catch (IOException error) {
            return "shell probe failed: " + cleanSingleLine(
                    error.getMessage() == null
                            ? error.getClass().getSimpleName()
                            : error.getMessage(),
                    240);
        }
    }

    private static void appendPlatformDetails(
            final StringBuilder report,
            final Context context,
            final PlatformDriver platform) {
        final PlatformFeatures features = platform.features();
        report.append("Platform features: wired=")
                .append(features.wiredDesktop)
                .append(", wireless=").append(features.wirelessDesktop)
                .append(", internalAudioCapture=")
                .append(platform.audioCapture().isAvailable())
                .append(", pointerObservation=")
                .append(platform.pointer().isAvailable())
                .append(", outputControls=")
                .append(platform.projection().supportsOutputConfiguration())
                .append(", phoneUi=")
                .append(platform.phoneUi().isAvailable())
                .append('\n');
        platform.diagnostics().appendCompatibilityReport(report, context);
        report.append("Phone screen guard: active=").append(PhoneDisplayGuard.isActive())
                .append(", screenOff=").append(PhoneDisplayGuard.isScreenOff())
                .append(", protectedUids=").append(PhoneDisplayGuard.protectedUidSummary()).append('\n');
    }

    private static void appendDisplays(final StringBuilder report, final Context context) {
        report.append("## Displays\n");
        appendExternalDisplayMode(report);
        final DisplayManager manager = context.getSystemService(DisplayManager.class);
        if (manager == null) {
            report.append("DisplayManager unavailable\n\n");
            return;
        }
        final Display[] displays = manager.getDisplays();
        if (displays.length == 0) {
            report.append("No displays reported\n\n");
            return;
        }
        for (final Display display : displays) {
            final android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
            display.getRealMetrics(metrics);
            final Display.Mode mode = display.getMode();
            report.append("- id=").append(display.getDisplayId())
                    .append(" name=").append(cleanSingleLine(DisplayNames.name(display), 120))
                    .append(" systemName=").append(cleanSingleLine(display.getName(), 120))
                    .append(" flags=0x").append(Integer.toHexString(display.getFlags()))
                    .append(" state=").append(display.getState())
                    .append(" size=").append(metrics.widthPixels)
                    .append('x').append(metrics.heightPixels)
                    .append(" dpi=").append(metrics.densityDpi)
                    .append(" rotation=").append(display.getRotation());
            if (mode != null) {
                report.append(" mode=")
                        .append(mode.getPhysicalWidth())
                        .append('x')
                        .append(mode.getPhysicalHeight())
                        .append('@')
                        .append(Math.round(mode.getRefreshRate()));
            }
            final Display.Mode[] supportedModes = display.getSupportedModes();
            if (supportedModes.length > 0) {
                report.append(" supportedModes=[");
                for (int index = 0; index < supportedModes.length; index++) {
                    if (index > 0) {
                        report.append(',');
                    }
                    final Display.Mode supportedMode = supportedModes[index];
                    report.append(supportedMode.getPhysicalWidth())
                            .append('x')
                            .append(supportedMode.getPhysicalHeight())
                            .append('@')
                            .append(Math.round(
                                    supportedMode.getRefreshRate()));
                }
                report.append(']');
            }
            report
                    .append('\n');
        }
        report.append('\n');
    }

    private static void appendExternalDisplayMode(StringBuilder report) {
        if (!ShellAccess.isReady()) return;
        try {
            var mode = ShellAccess.readSystemSwitch(SystemSettingSwitch.Key.MIRROR);
            report.append("Mirror built-in display: ").append(mode).append('\n');
        } catch (IOException | RuntimeException error) {
            report.append("External display mode unavailable: ")
                    .append(cleanSingleLine(ShellAccess.usefulMessage(error), 240)).append('\n');
        }
    }

    private static void appendShellProbe(
            final StringBuilder report,
            final DeviceSetupManager.Audit audit) {
        if (!audit.shellReady) {
            return;
        }
        report.append("## Privileged service capability probe\n");
        try {
            report.append(ShellAccess.probeCapabilities());
        } catch (IOException | RuntimeException error) {
            report.append("probe=failed | ")
                    .append(cleanSingleLine(
                            error.getMessage() == null
                                    ? error.getClass().getSimpleName()
                                    : error.getMessage(),
                            600))
                    .append('\n');
        }
        report.append('\n');
    }

    private static void appendInputDevices(final StringBuilder report) {
        report.append("## External input devices\n");
        boolean found = false;
        for (final int id : InputDevice.getDeviceIds()) {
            final InputDevice device = InputDevice.getDevice(id);
            if (device == null || (!device.isExternal() && !device.isVirtual())) {
                continue;
            }
            found = true;
            report.append("- id=").append(id)
                    .append(" name=").append(cleanSingleLine(device.getName(), 160))
                    .append(" external=").append(device.isExternal())
                    .append(" virtual=").append(device.isVirtual())
                    .append(" keyboardType=").append(device.getKeyboardType())
                    .append(" sources=0x")
                    .append(Integer.toHexString(device.getSources()))
                    .append('\n');
        }
        if (!found) {
            report.append("None reported\n");
        }
        report.append('\n');
    }

    private static void appendEvents(final StringBuilder report, final Context context) {
        report.append("## Recorded compatibility events\n");
        final String events = selectRecentRecordedEvents(
                readFile(new File(
                        context.getFilesDir(), EVENT_FILE + ".previous"))
                        + readFile(new File(
                                context.getFilesDir(), EVENT_FILE)),
                MAX_REPORTED_EVENT_CHARS);
        if (events.isEmpty()) {
            report.append("No recorded events\n");
        } else {
            report.append(events);
        }
        report.append('\n');
    }

    private static void appendAutomationEvents(final StringBuilder report) {
        report.append("## Recent desktop runtime events\n");
        String events = "";
        try {
            events = formatAutomationEvents(
                    DesktopAutomationEventJournal.snapshot(
                            0L, MAX_AUTOMATION_EVENT_COUNT),
                    MAX_AUTOMATION_EVENT_CHARS);
        } catch (JSONException error) {
            Log.w(TAG, "could not encode desktop runtime events", error);
        }
        report.append(events.isEmpty()
                ? "No runtime events available\n" : events)
                .append('\n');
    }

    static String formatAutomationEvents(
            final JSONArray events,
            final int maxChars) {
        if (events == null || events.length() == 0 || maxChars <= 0) {
            return "";
        }
        final List<String> selected = new ArrayList<>();
        int selectedChars = 0;
        for (int index = events.length() - 1; index >= 0; index--) {
            final String line = String.valueOf(events.opt(index)) + '\n';
            if (selectedChars + line.length() > maxChars) {
                break;
            }
            selected.add(line);
            selectedChars += line.length();
        }
        Collections.reverse(selected);
        final StringBuilder result = new StringBuilder(selectedChars);
        for (final String line : selected) {
            result.append(line);
        }
        return result.toString();
    }

    static String filterRecordedEvents(final String events) {
        return selectRecentRecordedEvents(events, Integer.MAX_VALUE);
    }

    static String selectRecentRecordedEvents(
            final String events,
            final int maxChars) {
        if (events == null || events.isEmpty() || maxChars <= 0) {
            return "";
        }
        final List<String> blocks = splitEventBlocks(events);
        final List<String> selected = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        int selectedChars = 0;
        int processFailures = 0;
        for (int index = blocks.size() - 1; index >= 0; index--) {
            final String event = blocks.get(index);
            if (isStaticAuditEvent(event)) {
                continue;
            }
            final int timestampEnd = event.indexOf(" | ");
            final String signature = timestampEnd < 0
                    ? event : event.substring(timestampEnd + 3);
            if (!seen.add(signature)) {
                continue;
            }
            if ((event.contains(" | DESKTOP-PROCESS-CRASH-001 | ")
                    || event.contains(" | DESKTOP-PROCESS-ANR-001 | "))
                    && ++processFailures > MAX_REPORTED_PROCESS_FAILURES) continue;
            if (selectedChars + event.length() > maxChars) {
                break;
            }
            selected.add(event);
            selectedChars += event.length();
        }
        Collections.reverse(selected);
        final StringBuilder result = new StringBuilder(selectedChars);
        for (final String event : selected) {
            result.append(event);
        }
        return result.toString();
    }

    private static List<String> splitEventBlocks(final String events) {
        final List<String> blocks = new ArrayList<>();
        StringBuilder block = null;
        for (final String line : events.split("(?<=\\n)")) {
            if (isEventHeader(line)) {
                if (block != null) {
                    blocks.add(block.toString());
                }
                block = new StringBuilder(line);
            } else if (block != null) {
                block.append(line);
            }
        }
        if (block != null) {
            blocks.add(block.toString());
        }
        return blocks;
    }

    private static boolean isEventHeader(final String line) {
        final int firstSeparator = line.indexOf(" | ");
        return !line.isEmpty() && !Character.isWhitespace(line.charAt(0))
                && firstSeparator > 0
                && line.indexOf(" | ", firstSeparator + 3)
                        > firstSeparator + 3;
    }

    private static boolean isStaticAuditEvent(final String event) {
        return event.contains(" | PLATFORM-001 | ")
                || event.contains(" | PROFILE-001 | ")
                || event.contains(" | SHIZUKU-001 | ");
    }

    private static void appendMagicDeskLogcat(final StringBuilder report) {
        report.append("## Recent MagicDesk logcat\n");
        final String command = "/system/bin/logcat -d -v threadtime -t 600 "
                + "MagicDesk:V MagicDeskDesktopOps:V MagicDeskFreeform:V "
                + "MagicDeskNativeDesktop:V MagicDeskNotifications:V MagicDeskPanels:V "
                + "MagicDeskProfiles:V MagicDeskRightButton:V MagicDeskKeys:V "
                + "MagicDeskSetup:V MagicDeskTaskReuse:V MagicDeskTasks:V "
                + "MagicDeskWallpaper:V MagicDeskWatcher:V MagicDeskRecording:V "
                + "MagicDeskPhoneDisplay:V '*:S'";
        final String output = runCommand(command, MAX_LOGCAT_CHARS);
        report.append(output.isEmpty() ? "No MagicDesk log entries available\n" : output);
        if (!output.endsWith("\n")) {
            report.append('\n');
        }
    }

    private static void appendApplicationPresentationProfiles(
            final StringBuilder report) {
        final Map<AppIdentity, AppPresentationProfile> profiles =
                AppPresentationProfileStore.loadAll();
        final List<AppIdentity> packages = new ArrayList<>(profiles.keySet());
        packages.sort(java.util.Comparator.comparing(AppIdentity::persistentKey));
        report.append("Application presentation profiles: count=")
                .append(packages.size());
        if (!packages.isEmpty()) {
            report.append(", values=");
            final int limit = Math.min(
                    packages.size(),
                    MAX_REPORTED_APP_PRESENTATION_PROFILES);
            for (int index = 0; index < limit; index++) {
                if (index > 0) {
                    report.append(',');
                }
                final AppIdentity packageName = packages.get(index);
                report.append(packageName.persistentKey())
                        .append('=')
                        .append(profiles.get(packageName).scalePercent)
                        .append('%');
            }
            if (limit < packages.size()) {
                report.append(",...");
            }
        }
        report.append('\n');
    }

    public static void appendCheck(final StringBuilder report, final String code,
            final boolean passed, final String label, final String detail) {
        report.append(passed ? "PASS" : "WARN")
                .append(" [").append(code).append("] ")
                .append(label).append(": ")
                .append(cleanSingleLine(detail, 500))
                .append('\n');
    }

    private static void appendWindowSetting(StringBuilder report, String code, String label,
            String actual, boolean keep) {
        if (keep) {
            report.append("INFO [").append(code).append("] ").append(label)
                    .append(": using firmware policy, actual=")
                    .append(TextUtils.isEmpty(actual) ? "<empty>" : actual).append('\n');
        } else {
            appendCheck(report, code, "1".equals(actual), label, expectedValue("1", actual));
        }
    }

    private static String expectedValue(final String expected, final String actual) {
        return "expected=" + expected + ", actual="
                + (TextUtils.isEmpty(actual) ? "<empty>" : actual);
    }

    static String optionalWindowingPropertyValue(final String actual) {
        return "recommended=false, actual="
                + (actual == null || actual.isEmpty() ? "<empty>" : actual)
                + "; optional, does not block Desktop; "
                + "actual window support is verified by the desktop self-test";
    }

    static String readFile(final File file) {
        if (!file.isFile()) {
            return "";
        }
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            final long length = input.length();
            final int count = (int) Math.min(length, MAX_EVENT_FILE_BYTES);
            input.seek(length - count);
            final byte[] bytes = new byte[count];
            input.readFully(bytes);
            // Event selection already discards an incomplete leading block.
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return "";
        }
    }

    private static String runCommand(final String command, final int maxChars) {
        try {
            final String output = ShellAccess.run(command);
            return BoundedText.prefix(output, maxChars);
        } catch (IOException e) {
            return "Probe failed: " + cleanSingleLine(e.getMessage(), 500) + '\n';
        }
    }

    static String shellLauncherDetail(final ShellBackend backend, final String selectedManager) {
        return backend == ShellBackend.SHIZUKU
                ? "selectedManager=" + selectedManager
                : "launcher=su (no Shizuku manager)";
    }

    static String cleanSingleLine(final String value, final int maxLength) {
        if (value == null) {
            return "";
        }
        return cleanMultiline(value, maxLength)
                .replace('\n', ' ')
                .replace('\r', ' ')
                .trim();
    }

    static String cleanMultiline(final String value, final int maxLength) {
        if (value == null) {
            return "";
        }
        final String normalized = value.replace("\u0000", "");
        return normalized.length() <= maxLength
                ? normalized : BoundedText.prefix(normalized, maxLength) + "...";
    }

    static String formatFailure(final Throwable error) {
        final String summary = "causes: " + FailureDiagnostics.describe(error, 800) + '\n';
        final StringWriter value = new StringWriter();
        error.printStackTrace(new PrintWriter(value));
        return summary + FailureDiagnostics.bounded(value.toString().replace("\u0000", ""),
                MAX_EVENT_DETAIL_CHARS - summary.length());
    }

    private static String utcNow() {
        final SimpleDateFormat format =
                new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date());
    }

    private static final class CrashHandler implements Thread.UncaughtExceptionHandler {
        private final Thread.UncaughtExceptionHandler mPrevious;

        CrashHandler(final Thread.UncaughtExceptionHandler previous) {
            mPrevious = previous;
        }

        @Override
        public void uncaughtException(final Thread thread, final Throwable error) {
            try {
                record("CRASH-001", "MagicDesk terminated unexpectedly",
                        "thread=" + (thread == null ? "unknown" : thread.getName()), error);
            } finally {
                if (mPrevious != null) {
                    mPrevious.uncaughtException(thread, error);
                }
            }
        }
    }
}
