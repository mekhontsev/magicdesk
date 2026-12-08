package io.github.mekhontsev.magicdesk;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class DeviceSetupActivity extends Activity {
    private static final String TAG = "MagicDeskSetup";
    private static final String EXTRA_MANUAL = "manual_setup";
    private static final int REQUEST_NOTIFICATIONS = 1;

    private DeviceSetupView mSetupView;
    private boolean mManual;
    private boolean mBusy;
    private boolean mShellChangedWhileBusy;
    private boolean mContentCreated;
    private boolean mRestrictionsConfirmation;
    private DeviceSetupManager.Audit mAudit;
    private SessionProfile mSessionProfile;
    private final ShellAccess.StateListener mShellStateListener =
            state -> handleShellStateChanged();

    static Intent createLaunchIntent(final Context context) {
        return new Intent(context, DeviceSetupActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    static Intent createManualIntent(final Context context) {
        return new Intent(context, DeviceSetupActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                .putExtra(EXTRA_MANUAL, true);
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DesktopTaskDescription.apply(this, R.string.action_device_setup, R.drawable.ic_magicdesk);
        if (!RuntimeCapabilities.allowsDesktop(android.os.Build.VERSION.SDK_INT)) {
            android.widget.Toast.makeText(this, RuntimeCapabilities.supportsDesktop(android.os.Build.VERSION.SDK_INT)
                    ? R.string.limit_desktop_disabled : R.string.capability_android_15_required,
                    android.widget.Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        mSessionProfile = SessionProfile.fromLaunchIntent(this, getIntent());
        mManual = getIntent().getBooleanExtra(EXTRA_MANUAL, false);
        mSetupView = new DeviceSetupView(this);
        if (mManual) {
            ensureSetupContent();
        }
        ShellAccess.addStateListener(mShellStateListener);
        runAudit();
    }

    @Override
    protected void onDestroy() {
        ShellAccess.removeStateListener(mShellStateListener);
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(final Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        mSessionProfile = SessionProfile.fromLaunchIntent(this, intent);
        mManual = intent.getBooleanExtra(EXTRA_MANUAL, false);
        if (mManual) {
            ensureSetupContent();
        }
        if (mContentCreated) {
            mSetupView.setDetailed(mManual);
        }
        runAudit();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mContentCreated && !mBusy) {
            runAudit();
        }
    }

    private void ensureSetupContent() {
        if (mContentCreated) {
            return;
        }
        setContentView(mSetupView.create());
        mContentCreated = true;
        mSetupView.setDetailed(mManual);
    }

    void showDisplayTargetChooser(final View ignored) {
        final List<SessionProfile.DisplayTarget> targetList = new ArrayList<>();
        final List<String> labelList = new ArrayList<>();
        addDisplayTarget(targetList, labelList,
                SessionProfile.DisplayTarget.AUTO,
                R.string.setup_display_auto);
        addDisplayTarget(targetList, labelList,
                SessionProfile.DisplayTarget.PRIMARY,
                R.string.setup_display_primary);
        addDisplayTarget(targetList, labelList,
                SessionProfile.DisplayTarget.CURRENT,
                R.string.setup_display_current);
        if (PlatformDrivers.current().features().supportsExternalDesktop()) {
            addDisplayTarget(targetList, labelList,
                    SessionProfile.DisplayTarget.EXTERNAL,
                    R.string.setup_display_external);
        }
        final SessionProfile.DisplayTarget[] targets = targetList.toArray(
                new SessionProfile.DisplayTarget[0]);
        final String[] labels = labelList.toArray(new String[0]);
        UiDialogs.builder(this)
                .setTitle(R.string.setup_choose_display_target)
                .setSingleChoiceItems(
                        labels,
                        indexOf(targets, mSessionProfile.displayTarget),
                        (dialog, which) -> {
                            mSessionProfile =
                                    mSessionProfile.withDisplayTarget(targets[which]);
                            mSessionProfile.save(this);
                            dialog.dismiss();
                            renderProfileSelection();
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void addDisplayTarget(
            final List<SessionProfile.DisplayTarget> targets,
            final List<String> labels,
            final SessionProfile.DisplayTarget target,
            final int labelResId) {
        targets.add(target);
        labels.add(getString(labelResId));
    }

    private static <T> int indexOf(final T[] values, final T target) {
        for (int index = 0; index < values.length; index++) {
            if (values[index] == target) {
                return index;
            }
        }
        return 0;
    }

    private void runAudit() {
        checkSetup(R.string.setup_status_checking, null, true);
    }

    private void renderAudit(final DeviceSetupManager.Audit audit) {
        mSetupView.setDetailed(mManual);
        mSetupView.setVendorWindowingVisible(
                audit.platform.windowing().restrictionsPropertyKey() != null
                        || audit.platform.windowing()
                                .roundedCornersPropertyKey() != null);
        renderProfileSelection();
        setStatusValue(mSetupView.deviceValue(),
                audit.compatibleDevice
                        ? getString(deviceSupportLabel(audit.firmwareSupport),
                                audit.manufacturer, audit.model)
                        : getString(R.string.setup_value_unsupported,
                                audit.manufacturer, audit.model),
                audit.compatibleDevice);
        setStatusValue(
                mSetupView.shellValue(),
                getString(audit.shellReady
                        ? R.string.setup_value_available
                        : R.string.setup_value_unavailable),
                audit.shellReady);
        setStatusValue(mSetupView.restrictionsValue(),
                audit.restrictionsValue.isEmpty()
                        ? getString(R.string.setup_value_unset) : audit.restrictionsValue,
                audit.restrictionsDisabled);
        setStatusValue(mSetupView.cornersValue(),
                audit.roundedCornersValue.isEmpty()
                        ? getString(R.string.setup_value_unset) : audit.roundedCornersValue,
                audit.roundedCornersDisabled);
        setStatusValue(mSetupView.rebootValue(),
                getString(audit.rebootRequired
                        ? R.string.setup_value_required : R.string.setup_value_not_required),
                !audit.rebootRequired);
        mSetupView.buildValue().setText(getString(
                R.string.setup_build_value, audit.androidRelease, audit.fingerprint));

        mSetupView.primaryAction().setVisibility(View.VISIBLE);
        mSetupView.setSecondaryActionsVisible(
                mManual || audit.shellReady,
                audit.shellReady);
        mSetupView.restoreAction().setText(R.string.setup_action_restore);
        mSetupView.restoreAction().setEnabled(audit.shellReady);
        mSetupView.restoreAction().setOnClickListener(view -> confirmRestore());

        if (audit.shellState.backend.usesRoot() && !audit.shellReady) {
            mSetupView.summary().setText(audit.shellState.error);
            UiAppearance.text(mSetupView.summary(), UiColor.ATTENTION);
            mSetupView.primaryAction().setText(R.string.setup_action_allow_root);
            mSetupView.primaryAction().setOnClickListener(view -> requestShellPermission());
            setCloseAction();
            return;
        }
        if (!audit.shellState.running) {
            mSetupView.summary().setText(audit.shellState.installed
                    ? R.string.setup_status_shizuku_stopped
                    : R.string.setup_status_shizuku_not_installed);
            UiAppearance.text(mSetupView.summary(), UiColor.ATTENTION);
            mSetupView.primaryAction().setText(audit.shellState.installed
                    ? R.string.setup_action_open_shizuku
                    : R.string.setup_action_get_shizuku);
            mSetupView.primaryAction().setOnClickListener(
                    view -> ShellAccess.openManagerOrWebsite(this));
            setCloseAction();
            return;
        }
        if (!audit.shellState.permissionGranted) {
            mSetupView.summary().setText(R.string.setup_status_shizuku_permission);
            UiAppearance.text(mSetupView.summary(), UiColor.ATTENTION);
            mSetupView.primaryAction().setText(R.string.setup_action_allow_shizuku);
            mSetupView.primaryAction().setOnClickListener(
                    view -> requestShellPermission());
            setCloseAction();
            return;
        }
        if (!audit.shellReady) {
            mSetupView.summary().setText(getString(
                    R.string.setup_status_shell_failed,
                    audit.runtimeError));
            UiAppearance.text(mSetupView.summary(), UiColor.DANGER);
            mSetupView.primaryAction().setText(R.string.setup_action_recheck);
            mSetupView.primaryAction().setOnClickListener(view -> requestShellPermission());
            setCloseAction();
            return;
        }
        if (!audit.compatibleDevice) {
            mSetupView.summary().setText(R.string.setup_status_unsupported);
            UiAppearance.text(mSetupView.summary(), UiColor.DANGER);
            mSetupView.primaryAction().setText(R.string.setup_action_recheck);
            mSetupView.primaryAction().setOnClickListener(view -> runAudit());
            setCloseAction();
            return;
        }
        if (audit.rebootRequired) {
            mSetupView.summary().setText(R.string.setup_status_reboot_required);
            UiAppearance.text(mSetupView.summary(), UiColor.ATTENTION);
            mSetupView.primaryAction().setText(R.string.setup_action_reboot_now);
            mSetupView.primaryAction().setOnClickListener(view -> confirmReboot());
            mSetupView.secondaryAction().setText(R.string.setup_action_later);
            mSetupView.secondaryAction().setOnClickListener(view -> finishSetupScreen());
            return;
        }
        if (!audit.configurationReady && audit.shellReady) {
            mSetupView.summary().setText(
                    R.string.setup_status_configuration_required);
            UiAppearance.text(mSetupView.summary(), UiColor.ATTENTION);
            mSetupView.primaryAction().setText(
                    R.string.setup_window_choices);
            mSetupView.primaryAction().setOnClickListener(
                    view -> chooseWindowSetup());
            setCloseAction();
            return;
        }
        mSetupView.summary().setText(audit.keepWindowSettings
                ? R.string.setup_window_current_status : R.string.setup_status_ready);
        UiAppearance.text(mSetupView.summary(), UiColor.ACCENT);
        mSetupView.primaryAction().setText(mManual
                ? R.string.setup_action_done : R.string.setup_action_continue);
        mSetupView.primaryAction().setOnClickListener(view -> startMagicDesk());
        if (mManual) {
            mSetupView.secondaryAction().setText(R.string.setup_window_choices);
            mSetupView.secondaryAction().setOnClickListener(view -> chooseWindowSetup());
        } else {
            mSetupView.secondaryAction().setText(R.string.setup_action_recheck);
            mSetupView.secondaryAction().setOnClickListener(view -> runAudit());
        }
    }

    private void setCloseAction() {
        mSetupView.secondaryAction().setText(mManual
                ? android.R.string.cancel : R.string.setup_action_exit);
        mSetupView.secondaryAction().setOnClickListener(view -> finishSetupScreen());
    }

    private void renderProfileSelection() {
        if (mSetupView.displayTargetValue() != null) {
            mSetupView.displayTargetValue().setText(displayTargetLabel(
                    mSessionProfile.displayTarget));
            UiAppearance.text(mSetupView.displayTargetValue(), UiColor.ACCENT);
        }
    }

    private static int deviceSupportLabel(
            final PlatformSupportLevel support) {
        switch (support) {
            case MAINTAINER_VERIFIED:
                return R.string.setup_value_supported;
            case COMMUNITY_TESTED:
                return R.string.setup_value_supported_community;
            case UNVERIFIED:
            default:
                return R.string.setup_value_supported_unverified;
        }
    }

    private int displayTargetLabel(final SessionProfile.DisplayTarget target) {
        switch (target) {
            case PRIMARY:
                return R.string.setup_display_primary;
            case CURRENT:
                return R.string.setup_display_current;
            case EXTERNAL:
                return R.string.setup_display_external;
            case AUTO:
            default:
                return R.string.setup_display_auto;
        }
    }

    private void chooseWindowSetup() {
        UiDialogs.builder(this)
                .setTitle(R.string.setup_window_choices)
                .setItems(new String[]{getString(R.string.setup_window_keep),
                        getString(R.string.setup_window_override)}, (dialog, choice) -> {
                    if (choice == 0) {
                        checkSetup(R.string.setup_status_checking,
                                () -> DeviceSetupManager.keepWindowSettings(getApplicationContext()), true);
                    } else {
                        UiDialogs.builder(this)
                                .setTitle(R.string.setup_window_override)
                                .setMessage(R.string.setup_window_override_warning)
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(R.string.setup_action_configure, (d, which) ->
                                        runOperation(R.string.setup_status_applying,
                                                () -> DeviceSetupManager.configure(getApplicationContext())))
                                .show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    void confirmDeviceRestrictions(final View ignored) {
        if (mBusy || mRestrictionsConfirmation || mAudit == null
                || !DesktopDecorationSettings.canChange(mAudit.platform.windowing())) return;
        final var driver = mAudit.platform.windowing();
        final boolean expected = !mAudit.restrictionsDisabled;
        mRestrictionsConfirmation = true;
        final var dialog = UiDialogs.builder(this)
                .setTitle(R.string.setup_change_device_restrictions)
                .setMessage(expected ? R.string.setup_disable_device_restrictions_confirm
                        : R.string.setup_enable_device_restrictions_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.setup_apply_restart_system_ui, (d, which) ->
                        runOperation(R.string.setup_restarting_system_ui, () -> {
                            DesktopDecorationSettings.apply(getApplicationContext(), driver, expected);
                            return DeviceSetupManager.audit(getApplicationContext());
                        })).create();
        dialog.setOnDismissListener(d -> mRestrictionsConfirmation = false);
        dialog.show();
    }

    private void startMagicDesk() {
        if (mBusy) {
            return;
        }
        continueFromSetup();
    }

    private void continueFromSetup() {
        if (mManual) {
            DeviceSetupManager.authorizeRuntime(this);
            final int currentDisplayId = currentDisplayId();
            if (resolveLaunchDisplayId() == currentDisplayId
                    && DesktopRuntimeBridge.recreateShellOnDisplay(
                            currentDisplayId)) {
                finish();
            } else {
                launchMagicDesk();
            }
        } else {
            launchMagicDesk();
        }
    }

    private void requestShellPermission() {
        try {
            ShellAccess.requestPermission();
        } catch (RuntimeException error) {
            Log.w(TAG, "could not request privileged service access", error);
            Toast.makeText(
                    this,
                    getString(
                            R.string.setup_status_shell_failed,
                            error.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void handleShellStateChanged() {
        runOnUiThread(() -> {
            if (!isActivityUnavailable() && mSessionProfile != null) {
                if (mBusy) mShellChangedWhileBusy = true;
                else runAudit();
            }
        });
    }

    private void confirmRestore() {
        UiDialogs.builder(this)
                .setTitle(R.string.setup_restore_title)
                .setMessage(R.string.setup_restore_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.setup_action_restore,
                        (dialog, which) -> runOperation(
                                R.string.setup_status_restoring,
                                () -> DeviceSetupManager.restoreDefaults(getApplicationContext())))
                .show();
    }

    private void confirmReboot() {
        UiDialogs.builder(this)
                .setTitle(R.string.setup_reboot_title)
                .setMessage(R.string.setup_reboot_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.setup_action_reboot_now,
                        (dialog, which) -> rebootDevice())
                .show();
    }

    private void rebootDevice() {
        setBusy(true, R.string.setup_status_rebooting);
        new Thread(() -> {
            try {
                DeviceSetupManager.reboot();
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "reboot failed", e);
                runOnUiThread(() -> {
                    if (isActivityUnavailable()) {
                        return;
                    }
                    setBusy(false, 0);
                    showOperationError(e);
                    if (mAudit != null) {
                        renderAudit(mAudit);
                    }
                });
            }
        }, "MagicDeskSetupReboot").start();
    }

    private void runOperation(final int statusResId, final SetupOperation operation) {
        checkSetup(statusResId, operation, false);
    }

    private void checkSetup(final int statusResId, final SetupOperation operation,
            final boolean continueIfReady) {
        if (mBusy) {
            return;
        }
        mShellChangedWhileBusy = false;
        setBusy(true, statusResId);
        new Thread(() -> {
            try {
                final DeviceSetupManager.Audit audit = operation == null
                        ? DeviceSetupManager.audit(getApplicationContext()) : operation.run();
                runOnUiThread(() -> {
                    if (isActivityUnavailable()) {
                        return;
                    }
                    mBusy = false;
                    if (mShellChangedWhileBusy) {
                        checkSetup(R.string.setup_status_checking, null, continueIfReady);
                        return;
                    }
                    mAudit = audit;
                    DesktopSetupStatus.refresh(this);
                    if (continueIfReady && !mManual && audit.canEnterMagicDesk()) {
                        startMagicDesk();
                        return;
                    }
                    ensureSetupContent();
                    setBusy(false, 0);
                    renderAudit(audit);
                });
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, operation == null ? "device audit failed" : "setup operation failed", e);
                runOnUiThread(() -> {
                    if (isActivityUnavailable()) {
                        return;
                    }
                    ensureSetupContent();
                    setBusy(false, 0);
                    if (operation != null || !mShellChangedWhileBusy) showOperationError(e);
                    if (operation != null || mShellChangedWhileBusy) {
                        checkSetup(R.string.setup_status_checking, null, continueIfReady);
                    }
                });
            }
        }, operation == null ? "MagicDeskSetupAudit" : "MagicDeskSetupOperation").start();
    }

    private void showOperationError(final Throwable error) {
        final String message = error.getMessage() == null
                ? error.getClass().getSimpleName() : error.getMessage();
        final String errorCode = "SETUP-001";
        CompatibilityDiagnostics.record(
                errorCode, "Device setup failed", message, error);
        UiDialogs.builder(this)
                .setTitle(R.string.setup_error_title)
                .setMessage(getString(
                        R.string.setup_error_with_code, message, errorCode))
                .setNeutralButton(R.string.action_diagnostics,
                        (dialog, which) -> startActivity(
                                DiagnosticsActivity.createIntent(this)))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void setBusy(final boolean busy, final int statusResId) {
        mBusy = busy;
        if (!mContentCreated) {
            return;
        }
        if (statusResId != 0) {
            mSetupView.summary().setText(statusResId);
            UiAppearance.text(mSetupView.summary(), UiColor.ACCENT);
        }
        mSetupView.primaryAction().setEnabled(!busy);
        mSetupView.diagnosticsAction().setEnabled(!busy);
        mSetupView.secondaryAction().setEnabled(!busy);
        mSetupView.restoreAction().setEnabled(!busy);
        mSetupView.setRestrictionsEnabled(!busy && mAudit != null
                && DesktopDecorationSettings.canChange(mAudit.platform.windowing()));
    }

    private void setStatusValue(
            final TextView view, final String text, final boolean ready) {
        view.setText(text);
        UiAppearance.text(view, ready ? UiColor.ACCENT : UiColor.ATTENTION);
    }

    private void launchMagicDesk() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[] {Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
            return;
        }
        launchMagicDeskAfterPermission();
    }

    @Override
    public void onRequestPermissionsResult(
            final int requestCode,
            final String[] permissions,
            final int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATIONS) {
            launchMagicDeskAfterPermission();
        }
    }

    private void launchMagicDeskAfterPermission() {
        DeviceSetupManager.authorizeRuntime(this);
        final int currentDisplayId = currentDisplayId();
        final boolean phoneControl =
                currentDisplayId == Display.DEFAULT_DISPLAY;
        final int launchDisplayId = phoneControl
                ? Display.DEFAULT_DISPLAY : resolveLaunchDisplayId();
        final DesktopDisplayTarget pendingTarget = phoneControl
                ? null : DesktopRuntimeBridge.getDesktopTarget(launchDisplayId);
        if (pendingTarget != null) {
            finishAndRemoveTask();
            new Thread(
                    () -> DesktopDisplayDriverSupport.showPrepared(pendingTarget),
                    "MagicDeskSetupDesktopResume").start();
            return;
        }
        // A Desktop host must be admitted by the session owner above, never
        // launched directly just because setup happened on an external screen.
        final Intent target = new Intent(this, ControlActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (launchDisplayId != currentDisplayId) {
            target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        }
        mSessionProfile.writeToIntent(target);
        final String action = getIntent().getStringExtra(DesktopShellActivity.EXTRA_ACTION);
        if (action != null) {
            target.putExtra(DesktopShellActivity.EXTRA_ACTION, action);
        }
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(launchDisplayId);
        startActivity(target, options.toBundle());
        finishAndRemoveTask();
    }

    private int currentDisplayId() {
        return getDisplay() == null
                ? Display.DEFAULT_DISPLAY : getDisplay().getDisplayId();
    }

    private int resolveLaunchDisplayId() {
        final int currentDisplayId = currentDisplayId();
        switch (mSessionProfile.displayTarget) {
            case PRIMARY:
                return Display.DEFAULT_DISPLAY;
            case CURRENT:
                return currentDisplayId;
            case EXTERNAL: {
                final int externalDisplayId = activeExternalDisplayId();
                if (externalDisplayId > Display.DEFAULT_DISPLAY) {
                    return externalDisplayId;
                }
                Toast.makeText(
                        this,
                        R.string.setup_status_external_unavailable,
                        Toast.LENGTH_LONG).show();
                return currentDisplayId;
            }
            case AUTO:
            default: {
                final int desktopDisplayId =
                        MagicDeskRuntime.inputDisplayId();
                return desktopDisplayId > Display.DEFAULT_DISPLAY
                        ? desktopDisplayId : currentDisplayId;
            }
        }
    }

    private int activeExternalDisplayId() {
        final int desktopDisplayId =
                MagicDeskRuntime.inputDisplayId();
        if (desktopDisplayId > Display.DEFAULT_DISPLAY) {
            return desktopDisplayId;
        }
        final android.hardware.display.DisplayManager displayManager =
                getSystemService(android.hardware.display.DisplayManager.class);
        if (displayManager == null) {
            return -1;
        }
        final Display[] displays = displayManager.getDisplays(
                android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        for (final Display display : displays) {
            if (display != null && display.getDisplayId() > Display.DEFAULT_DISPLAY) {
                return display.getDisplayId();
            }
        }
        return -1;
    }

    private void finishSetupScreen() {
        if (mManual) {
            finish();
        } else {
            finishAndRemoveTask();
        }
    }

    private boolean isActivityUnavailable() {
        return isFinishing() || isDestroyed();
    }

    private interface SetupOperation {
        DeviceSetupManager.Audit run() throws IOException;
    }
}
