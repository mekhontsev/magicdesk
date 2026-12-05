package io.github.mekhontsev.magicdesk;

import java.util.function.Supplier;
import org.json.JSONException;
import org.json.JSONObject;

/** Service prerequisites, distinct from client grants and desktop ownership. */
final class RuntimeCapabilities {
    static final int DESKTOP_MIN_SDK = 35;

    static boolean canAccessLocalNetwork(android.content.Context context) {
        return android.os.Build.VERSION.SDK_INT < 37
                || context.checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    enum Service { AUTOMATION, BUILTIN_UI, DISPLAYS, SHELL, TERMUX, TERMINAL, GRAPHICS, VIRTUAL_DISPLAY, DESKTOP }

    static boolean supportsDesktop(final int sdk) {
        return sdk >= DESKTOP_MIN_SDK;
    }

    static void requireDesktop() {
        if (!supportsDesktop(android.os.Build.VERSION.SDK_INT)) {
            throw new UnsupportedOperationException("Desktop requires Android 15 or newer");
        }
        if (!RuntimeLimits.active().desktopAllowed()) {
            throw new IllegalStateException("Desktop is disabled in Limits");
        }
    }

    static boolean allowsDesktop(int sdk) {
        return supportsDesktop(sdk) && RuntimeLimits.active().desktopAllowed();
    }

    private final int mSdk;
    private final boolean mShell;
    private final Supplier<String> mTermuxStatus;
    private final DesktopSetupStatus.State mDesktopSetup;
    private final FrameworkDesktopShellApi.Mode mDesktopShellMode;
    private final RuntimeLimits.Values mLimits;

    RuntimeCapabilities(final int sdk, final boolean shell, final boolean termuxInstalled,
            final boolean termuxAuthorized, final DesktopSetupStatus.State desktopSetup,
            final FrameworkDesktopShellApi.Mode desktopShellMode, final RuntimeLimits.Values limits) {
        this(sdk, shell, () -> termuxStatus(termuxInstalled, termuxAuthorized), desktopSetup, desktopShellMode, limits);
    }

    RuntimeCapabilities(int sdk, boolean shell, Supplier<String> termuxStatus, DesktopSetupStatus.State desktopSetup,
            FrameworkDesktopShellApi.Mode desktopShellMode, RuntimeLimits.Values limits) {
        mSdk = sdk;
        mShell = shell;
        mTermuxStatus = termuxStatus;
        mDesktopSetup = desktopSetup;
        mDesktopShellMode = supportsDesktop(sdk) && limits.desktopAllowed() && shell
                ? desktopShellMode : FrameworkDesktopShellApi.Mode.UNKNOWN;
        mLimits = limits;
    }

    static RuntimeCapabilities current(final android.content.Context context) {
        return current(ShellAccess.currentSnapshot(), () -> termuxStatus(TermuxIntegration.inspect(context)));
    }

    static RuntimeCapabilities current(ShellAccess.Snapshot shell, TermuxIntegration.Endpoint termux) {
        return current(shell, () -> termuxStatus(termux));
    }

    private static String termuxStatus(TermuxIntegration.Endpoint termux) {
        return termuxStatus(termux.installed, termux.available());
    }

    private static String termuxStatus(boolean installed, boolean authorized) {
        return !installed ? "termux" : authorized ? "" : "termux_run_command";
    }

    private static RuntimeCapabilities current(ShellAccess.Snapshot shell, Supplier<String> termuxStatus) {
        final DesktopSetupStatus.Snapshot setup = DesktopSetupStatus.current();
        return new RuntimeCapabilities(android.os.Build.VERSION.SDK_INT, shell.isReady(), termuxStatus, setup.state(),
                setup.audit() == null ? FrameworkDesktopShellApi.Mode.UNKNOWN : setup.audit().desktopShell.mode(),
                RuntimeLimits.active());
    }

    FrameworkDesktopShellApi.Mode desktopShellMode() { return mDesktopShellMode; }

    String missing(final Service service) {
        return switch (service) {
            case AUTOMATION, BUILTIN_UI, DISPLAYS, TERMINAL, GRAPHICS -> "";
            case SHELL, VIRTUAL_DISPLAY -> !mLimits.privilegedAllowed() ? "privileged_disabled" : mShell ? "" : "privileged_service";
            case TERMUX -> !mLimits.termux() ? "termux_disabled" : mTermuxStatus.get();
            case DESKTOP -> !supportsDesktop(mSdk) ? "android_15"
                    : !mLimits.desktop() ? "desktop_disabled" : !mLimits.privilegedAllowed() ? "privileged_disabled"
                    : !mShell ? "privileged_service" : switch (mDesktopSetup) {
                        case READY -> "";
                        case CHECKING -> "desktop_setup_checking";
                        case UNKNOWN -> "desktop_setup_unknown";
                        case SETUP_REQUIRED -> "desktop_setup";
                        case RESTART_REQUIRED -> "device_restart";
                    };
        };
    }

    int unavailableMessage(Service service) {
        return switch (missing(service)) {
            case "" -> 0;
            case "android_15" -> R.string.capability_android_15_required;
            case "privileged_service" -> R.string.capability_access_required;
            case "privileged_disabled" -> R.string.limit_privileged_disabled;
            case "termux_disabled" -> R.string.limit_termux_disabled;
            case "desktop_disabled" -> R.string.limit_desktop_disabled;
            case "termux" -> R.string.capability_termux_required;
            case "termux_run_command" -> R.string.capability_termux_permission_required;
            case "desktop_setup_checking" -> R.string.setup_status_checking;
            case "desktop_setup_unknown" -> R.string.control_desktop_unknown;
            case "desktop_setup" -> R.string.control_desktop_setup_required;
            case "device_restart" -> R.string.setup_status_reboot_required;
            default -> throw new IllegalStateException("Unknown service prerequisite");
        };
    }

    void require(android.content.Context context, Service service) {
        final int message = unavailableMessage(service);
        if (message != 0) throw new IllegalStateException(context.getString(message));
    }

    JSONObject toJson() throws JSONException {
        final JSONObject result = new JSONObject();
        for (final Service service : Service.values()) {
            final String missing = missing(service);
            final JSONObject state = new JSONObject().put("ready", missing.isEmpty())
                    .put("missing", missing).put("requiresDesktopSession", false);
            if (service == Service.DESKTOP) {
                state.put("minimumSdk", DESKTOP_MIN_SDK);
                state.put("shellMode", mDesktopShellMode.name().toLowerCase(java.util.Locale.ROOT));
            }
            result.put(service.name().toLowerCase(java.util.Locale.ROOT), state);
        }
        return result;
    }
}
