package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.AlertDialog;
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

    static int desktopStatus(RuntimeCapabilities capabilities) {
        return switch (capabilities.missing(RuntimeCapabilities.Service.DESKTOP)) {
            case "" -> switch (capabilities.desktopShellMode()) {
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

    static UiColor desktopColor(RuntimeCapabilities capabilities) {
        return desktopStatus(capabilities) == R.string.control_desktop_limited
                ? UiColor.ATTENTION : UiColor.ACCENT;
    }

    static void showDesktop(Activity activity, boolean canConfigure, Runnable access) {
        final var dialog = UiDialogs.builder(activity).setTitle(R.string.control_desktop_title)
                .setMessage("").setNegativeButton(R.string.action_close, null)
                .setNeutralButton(R.string.action_refresh, null)
                .setPositiveButton(R.string.control_desktop_setup, null).create();
        final Runnable render = () -> activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) return;
            final var capabilities = RuntimeCapabilities.current(activity);
            final var snapshot = DesktopSetupStatus.current();
            final String missing = capabilities.missing(RuntimeCapabilities.Service.DESKTOP);
            final StringBuilder message = new StringBuilder(activity.getString(desktopStatus(capabilities)));
            message.append("\n\n").append(activity.getString(R.string.control_desktop_android,
                    android.os.Build.VERSION.RELEASE, android.os.Build.VERSION.SDK_INT));
            message.append('\n').append(activity.getString(R.string.control_runtime_status,
                    ShellAccess.currentSnapshot().accessLabel()));
            if (snapshot.audit() != null && ShellAccess.isReady()) {
                message.append('\n').append(activity.getString(R.string.control_desktop_freeform,
                        activity.getString(snapshot.audit().freeformEnabled ? R.string.state_on : R.string.state_off)));
                message.append('\n').append(activity.getString(R.string.control_desktop_resizable,
                        activity.getString(snapshot.audit().resizableEnabled ? R.string.state_on : R.string.state_off)));
                message.append('\n').append(activity.getString(snapshot.audit().rebootRequired
                        ? R.string.setup_status_reboot_required : R.string.control_desktop_no_restart));
            }
            final int requirement = capabilities.unavailableMessage(RuntimeCapabilities.Service.DESKTOP);
            if (requirement != 0) message.append("\n\n").append(activity.getString(requirement));
            else message.append("\n\n").append(activity.getString(switch (capabilities.desktopShellMode()) {
                case NATIVE -> R.string.control_desktop_ready_details;
                case BASIC -> R.string.control_desktop_limited_details;
                case UNKNOWN -> R.string.control_desktop_unverified_details;
            }));
            if (ShellAccess.isReady() && !snapshot.error().isEmpty()) message.append("\n\n").append(snapshot.error());
            dialog.setMessage(message);
            final var setup = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            final boolean needsAccess = "privileged_service".equals(missing);
            setup.setText(needsAccess ? R.string.control_access_title : R.string.control_desktop_setup);
            setup.setEnabled(canConfigure && RuntimeCapabilities.allowsDesktop(android.os.Build.VERSION.SDK_INT));
            setup.setOnClickListener(view -> {
                dialog.dismiss();
                if (needsAccess) access.run();
                else activity.startActivity(DeviceSetupActivity.createManualIntent(activity));
            });
        });
        dialog.setOnDismissListener(ignored -> DesktopSetupStatus.removeListener(render));
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> DesktopSetupStatus.refresh(activity));
        DesktopSetupStatus.addListener(render);
        DesktopSetupStatus.refresh(activity);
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
        if (access.backend == ShellBackend.SHIZUKU) appendPackage(activity, message, IntegrationPackage.SHIZUKU);
        if (!access.error.isEmpty()) message.append("\n\n").append(access.error);
        if (pending) message.append("\n\n").append(activity.getString(R.string.access_restart_required));
        final var dialog = UiDialogs.builder(activity).setTitle(R.string.control_access_title)
                .setMessage(message).setNegativeButton(R.string.action_close, null)
                .setNeutralButton(R.string.control_integration_settings, (d, which) -> settings.run());
        if (canRequest && (pending || RuntimeLimits.active().privilegedAllowed() && !access.isReady())) {
            final int action = pending ? R.string.action_exit : access.backend == ShellBackend.ADB
                    ? R.string.setup_action_start_adb : R.string.control_access_setup;
            dialog.setPositiveButton(action, (d, which) -> request.run());
        }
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
