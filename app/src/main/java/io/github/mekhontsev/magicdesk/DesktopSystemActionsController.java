package io.github.mekhontsev.magicdesk;

import android.app.ActivityOptions;
import android.content.Intent;
import android.view.View;

final class DesktopSystemActionsController {
    private final DesktopShellActivity mActivity;

    DesktopSystemActionsController(final DesktopShellActivity activity) {
        mActivity = activity;
    }

    void showDesktop() {
        MagicDeskRuntime.toggleDesktopWorkspace(mActivity.getCurrentDisplayId());
    }

    void captureScreenshot() {
        mActivity.hideAllPanels();
        final View decor = mActivity.getWindow().getDecorView();
        if (!decor.isAttachedToWindow()) {
            DesktopOperations.captureScreenshot(mActivity.getCurrentDisplayId());
            return;
        }
        // Wait for the panel-host removal to reach the compositor before capture.
        decor.postOnAnimation(() ->
                decor.postOnAnimation(() -> DesktopOperations.captureScreenshot(mActivity.getCurrentDisplayId())));
    }

    void toggleRecording() {
        final DisplayRecordingController controller =
                DisplayRecordingController.get();
        final boolean starting = controller.snapshot().state
                == DisplayRecordingController.State.IDLE;
        mActivity.hideAllPanels();
        if (!starting) {
            controller.toggle(mActivity.getCurrentDisplayId());
            return;
        }
        final View decor = mActivity.getWindow().getDecorView();
        if (!decor.isAttachedToWindow()) {
            controller.toggle(mActivity.getCurrentDisplayId());
            return;
        }
        decor.postOnAnimation(() ->
                decor.postOnAnimation(() -> controller.toggle(mActivity.getCurrentDisplayId())));
    }

    void openDeviceSetup() {
        mActivity.hideAllPanels();
        mActivity.startActivity(
                DeviceSetupActivity.createManualIntent(mActivity),
                optionsForCurrentDisplay().toBundle());
    }

    void openControlPanel() {
        mActivity.hideAllPanels();
        PhoneControlPanelLauncher.open(mActivity);
    }

    void openFiles() {
        mActivity.hideAllPanels();
        try {
            mActivity.launchInternalWindow(
                    FileManagerActivity.createIntent(mActivity),
                    BuiltInDesktopAppCatalog.filesTarget(),
                    mActivity.getString(R.string.file_manager_title));
        } catch (RuntimeException error) {
            mActivity.setErrorStatus(
                    "FILES-001",
                    "Cannot open Files",
                    "display=" + mActivity.getCurrentDisplayId(),
                    error);
        }
    }

    void openDiagnostics() {
        mActivity.hideAllPanels();
        try {
            mActivity.launchInternalWindow(
                    DiagnosticsActivity.createIntent(mActivity),
                    BuiltInDesktopAppCatalog.diagnosticsTarget(),
                    mActivity.getString(R.string.diagnostics_title));
        } catch (RuntimeException error) {
            mActivity.setErrorStatus(
                    "DIAGNOSTICS-001",
                    "Cannot open compatibility diagnostics",
                    "display=" + mActivity.getCurrentDisplayId(),
                    error);
        }
    }

    void openConsole() {
        openConsole(CommandConsoleActivity.createIntent(mActivity));
    }

    void openTermuxConsole() {
        openConsole(CommandConsoleActivity.createTermuxIntent(mActivity));
    }

    void openConsole(final android.content.Intent intent) {
        mActivity.hideAllPanels();
        try {
            mActivity.launchInternalWindow(
                    intent,
                    CommandConsoleActivity.launchTarget(),
                    mActivity.getString(R.string.console_title));
        } catch (RuntimeException error) {
            mActivity.setErrorStatus(
                    "CONSOLE-001",
                    "Cannot open Console",
                    "display=" + mActivity.getCurrentDisplayId(),
                    error);
        }
    }

    void openTaskManager() {
        mActivity.hideAllPanels();
        try {
            mActivity.launchInternalWindow(
                    TaskManagerActivity.createIntent(mActivity),
                    TaskManagerActivity.launchTarget(),
                    mActivity.getString(R.string.task_manager_title));
        } catch (RuntimeException error) {
            mActivity.setErrorStatus(
                    "TASK-MANAGER-001",
                    "Cannot open Task Manager",
                    "display=" + mActivity.getCurrentDisplayId(),
                    error);
        }
    }

    void openActivityExplorer() {
        mActivity.hideAllPanels();
        try {
            mActivity.launchInternalWindow(
                    ActivityExplorerActivity.createIntent(mActivity),
                    ActivityExplorerActivity.launchTarget(),
                    mActivity.getString(R.string.activity_explorer_title));
        } catch (RuntimeException error) {
            mActivity.setErrorStatus(
                    "ACTIVITY-EXPLORER-001",
                    "Cannot open Activity Explorer",
                    "display=" + mActivity.getCurrentDisplayId(),
                    error);
        }
    }

    void openSettings() {
        mActivity.hideAllPanels();
        try {
            mActivity.launchInternalWindow(
                    SettingsActivity.createIntent(mActivity),
                    SettingsActivity.launchTarget(mActivity),
                    mActivity.getString(R.string.settings_title));
        } catch (RuntimeException error) {
            mActivity.setErrorStatus(
                    "SETTINGS-001",
                    "Cannot open MagicDesk settings",
                    "display=" + mActivity.getCurrentDisplayId(),
                    error);
        }
    }

    void openApplicationSettings(final AppIdentity application) {
        mActivity.hideAllPanels();
        try {
            final Intent intent = application == null
                    ? AppPresentationSettingsActivity.createIntent(mActivity)
                    : AppPresentationSettingsActivity.createIntent(
                            mActivity, application);
            mActivity.launchInternalWindow(
                    intent,
                    AppPresentationSettingsActivity.launchTarget(),
                    mActivity.getString(
                            R.string.app_presentation_profiles_title));
        } catch (RuntimeException error) {
            mActivity.setErrorStatus(
                    "APP-PRESENTATION-001",
                    "Cannot open application settings",
                    "display=" + mActivity.getCurrentDisplayId(),
                    error);
        }
    }

    /** Android's own Internet panel owns network selection; it opens on this Desktop's display. */
    void openNetworkSettings() {
        mActivity.hideAllPanels();
        try {
            mActivity.startActivity(new Intent(android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), optionsForCurrentDisplay().toBundle());
        } catch (RuntimeException error) {
            mActivity.setErrorStatus("NETWORK-001", "Cannot open network settings",
                    "display=" + mActivity.getCurrentDisplayId(), error);
        }
    }

    void openBluetoothSettings() {
        mActivity.hideAllPanels();
        try {
            mActivity.startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), optionsForCurrentDisplay().toBundle());
        } catch (RuntimeException error) {
            mActivity.setErrorStatus("BLUETOOTH-001", "Cannot open Bluetooth settings",
                    "display=" + mActivity.getCurrentDisplayId(), error);
        }
    }

    private ActivityOptions optionsForCurrentDisplay() {
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(mActivity.getCurrentDisplayId());
        return options;
    }
}
