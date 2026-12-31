package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;

/** Read-only integration summaries; authorization happens only through explicit actions. */
final class IntegrationStatusDialogs {
    private IntegrationStatusDialogs() { }

    static String processLimitLabel(Activity activity, Boolean disabled) {
        return activity.getString(R.string.child_process_status, activity.getString(
                disabled == null ? R.string.child_process_unknown : disabled ? R.string.state_off : R.string.state_on));
    }

    static String manualProcessLimitSetting(Activity activity) {
        return activity.getString(R.string.child_process_manual, activity.getString(R.string.settings_child_process_restrictions));
    }

    static void showProcessLimit(Activity activity) {
        boolean shell = ShellAccess.isReady();
        String message = activity.getString(R.string.child_process_explanation);
        if (!shell) message += "\n\n" + manualProcessLimitSetting(activity);
        UiDialogs.builder(activity).setTitle(processLimitLabel(activity, SystemChildProcessSetting.disabledOrUnknown(activity)))
                .setMessage(message).setNegativeButton(R.string.action_close, null)
                .setPositiveButton(shell ? R.string.settings_title : R.string.child_process_developer_options, (d, w) -> {
                    try {
                        if (shell) ToolApplications.openSibling(activity, SettingsActivity.childProcessIntent(activity),
                                error -> { if (error != null) showActionError(activity, error); });
                        else ExternalActivityNavigation.open(activity, new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
                    } catch (RuntimeException error) { showActionError(activity, error); }
                }).show();
    }

    private static void showActionError(Activity activity, Throwable error) {
        android.widget.Toast.makeText(activity, ShellAccess.usefulMessage(error), android.widget.Toast.LENGTH_LONG).show();
    }

    static int termuxStatus(TermuxIntegration.Endpoint endpoint) {
        return termuxStatus(endpoint, TermuxConnectionStatus.get().current(endpoint).state());
    }

    static int termuxStatus(TermuxIntegration.Endpoint endpoint, TermuxConnectionStatus.State state) {
        if (!endpoint.enabled) return R.string.control_status_disabled;
        if (!endpoint.installed) return R.string.control_termux_not_installed;
        if (!endpoint.available()) return R.string.control_termux_setup_required;
        return switch (state) {
            case CHECKING -> R.string.control_termux_status_checking;
            case READY -> R.string.control_status_ready;
            case FAILED -> R.string.control_termux_status_failed;
            case UNCHECKED, TIMED_OUT -> R.string.control_termux_available;
        };
    }

    static int desktopStatus(DesktopEngine engine, RuntimeCapabilities capabilities) {
        return switch (capabilities.missing(engine.service())) {
            case "" -> engine == DesktopEngine.MAGICDESK ? R.string.control_status_ready : switch (capabilities.desktopShellMode()) {
                case NATIVE -> R.string.control_status_ready;
                case BASIC -> R.string.control_desktop_limited;
                case UNKNOWN -> R.string.control_desktop_unverified;
            };
            case "desktop_setup_checking" -> R.string.control_desktop_checking;
            case "desktop_setup" -> R.string.control_desktop_setup;
            case "device_restart" -> R.string.control_desktop_restart;
            case "desktop_disabled", "privileged_disabled" -> R.string.control_status_disabled;
            default -> R.string.control_desktop_unavailable;
        };
    }

    static UiColor desktopColor(DesktopEngine engine, RuntimeCapabilities capabilities) {
        return desktopStatus(engine, capabilities) == R.string.control_desktop_limited
                ? UiColor.ATTENTION : UiColor.ACCENT;
    }

    static void showAccess(Activity activity, boolean canRequest, Runnable request, Runnable settings) {
        final var access = ShellAccess.currentSnapshot();
        final boolean pending = RuntimeLimits.restartRequired(activity);
        final StringBuilder message = new StringBuilder(activity.getString(
                R.string.control_runtime_status, access.accessLabel()));
        message.append('\n').append(activity.getString(R.string.control_access_backend, access.backend.label));
        if (access.isReady()) message.append('\n').append(activity.getString(R.string.control_access_uid, access.uid));
        message.append('\n').append(activity.getString(R.string.control_access_limit,
                activity.getString(RuntimeLimits.active().access().label)));
        if (!access.backend.usesRoot()) appendPackage(activity, message, IntegrationPackage.SHIZUKU);
        if (!access.error.isEmpty()) message.append("\n\n").append(access.error);
        if (pending) message.append("\n\n").append(activity.getString(R.string.access_restart_required));
        final var dialog = UiDialogs.builder(activity).setTitle(R.string.control_access_title)
                .setMessage(message).setNegativeButton(R.string.action_close, null)
                .setNeutralButton(R.string.control_integration_settings, (d, which) -> settings.run());
        if (canRequest && (pending || RuntimeLimits.active().privilegedAllowed() && !access.isReady())) dialog.setPositiveButton(
                pending ? R.string.action_exit : R.string.control_access_setup, (d, which) -> request.run());
        dialog.show();
    }

    static void showTermux(Activity activity, Runnable settings) {
        TermuxSetupDialog.show(activity, settings);
    }

    static void appendPackage(Activity activity, StringBuilder message, IntegrationPackage integration) {
        message.append('\n').append(activity.getString(R.string.control_integration_package, integration.selected()));
        final String configured = integration.configured(activity);
        if (integration.restartRequired(activity)) message.append('\n').append(activity.getString(
                R.string.settings_integration_restart_pending, configured));
    }

    static boolean openAppSettings(Activity activity, String packageName) {
        return ExternalActivityNavigation.open(activity, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)));
    }
}
