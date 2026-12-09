package io.github.mekhontsev.magicdesk;

import android.content.Intent;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

final class DesktopControlsController {
    private static final int DPI_MIN = DisplayDensityPolicy.MIN_DPI;
    private static final int DPI_STEP = DisplayDensityPolicy.DPI_STEP;
    private static final int DPI_BUTTON_STEP = 8;
    private static final int DPI_BUTTON_SIZE_DP = 40;
    private static final String SELECTED_INPUT_METHOD_SUBTYPE =
            "selected_input_method_subtype";

    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private final DesktopAudioPanelController mAudio;
    private final PlatformSystemControls mPlatformControls;
    private final PointerSpeedPanelController mPointerSpeed;
    private SeekBar mDpiSlider;
    private TextView mDpiValue;
    private final UiSubscriptions mDesktopSubscriptions = new UiSubscriptions();
    private final UiSubscriptions mPanelSubscriptions = new UiSubscriptions();
    DesktopControlsController(
            final DesktopShellActivity activity,
            final DesktopUiFactory ui, final DesktopMediaVolume volume) {
        mActivity = activity;
        mUi = ui;
        mAudio = new DesktopAudioPanelController(activity, ui, volume);
        mPlatformControls = PlatformDrivers.current()
                .createSystemControls(activity, ui);
        mPointerSpeed = new PointerSpeedPanelController(activity, ui);
    }

    void start() {
        mDesktopSubscriptions.start(scope -> {
            mPlatformControls.observeDesktop(scope);
            scope.receive(mActivity, Intent.ACTION_BATTERY_CHANGED, intent -> {
                mActivity.taskbar().updateBattery(intent);
                mPlatformControls.onBatteryChanged(intent);
            });
            final var resolver = mActivity.getContentResolver();
            HardwareKeyboardLayoutController.observe(scope, mActivity.taskbar()::updateKeyboardLayout);
            scope.observe(resolver, HardwareKeyboardLayoutController::refresh,
                    Settings.Secure.getUriFor(SELECTED_INPUT_METHOD_SUBTYPE),
                    Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD));
        });
    }

    void stop() {
        ResourceCleanup.run(mPanelSubscriptions::stop, mDesktopSubscriptions::stop);
    }

    void setQuickControlsVisible(final boolean visible) {
        if (!visible) { mPanelSubscriptions.stop(); return; }
        if (mDesktopSubscriptions.isActive()) mPanelSubscriptions.start(scope -> {
            mAudio.observe(scope);
            mPointerSpeed.observe(scope);
            mPlatformControls.observePanel(scope);
        });
    }

    /** One entry of the Start power menu. */
    record PowerAction(int label, boolean enabled, Runnable run) { }

    /** Lock, the phone screen and touchpad of an external Desktop, and exit; unavailable entries are disabled. */
    List<PowerAction> powerActions() {
        final List<PowerAction> actions = new ArrayList<>();
        actions.add(new PowerAction(R.string.action_lock_device, ShellAccess.isReady(), () -> {
            mActivity.hideAllPanels();
            DesktopOperations.lockDevice();
        }));
        final int displayId = mActivity.getCurrentDisplayId();
        if (DesktopScreenPolicy.isExternalDesktop(displayId)) {
            final boolean externalSession = DesktopScreenPolicy.isExternalDesktopSession(displayId, displayId);
            final DesktopDisplayTarget target = DesktopRuntimeBridge.getDesktopTarget(displayId);
            actions.add(new PowerAction(isPhoneScreenOff() ? R.string.action_phone_screen_on
                    : R.string.action_phone_screen_off, canTogglePhoneScreen(displayId), this::togglePhoneScreen));
            final boolean touchpad = externalSession && target != null && ShellAccess.isReady()
                    && DesktopDisplayDrivers.forTarget(target).features().phoneTouchpad;
            actions.add(new PowerAction(R.string.action_open_touchpad, touchpad, () -> {
                mActivity.hideAllPanels();
                DesktopOperations.openTouchpad();
            }));
        }
        actions.add(new PowerAction(R.string.action_close_desktop, true, mActivity::closeDesktop));
        if (ShellAccess.isReady()) {
            actions.add(new PowerAction(R.string.action_restart_device, true, () -> confirmPowerOff(true)));
            actions.add(new PowerAction(R.string.action_shut_down_device, true, () -> confirmPowerOff(false)));
        } else {
            // Without the privileged service, Android's own power menu offers these choices.
            actions.add(new PowerAction(R.string.action_system_power_menu,
                    DesktopShortcutService.isOverlayAvailable(), () -> {
                        mActivity.hideAllPanels();
                        DesktopShortcutService.showPowerDialog();
                    }));
        }
        return actions;
    }

    private void confirmPowerOff(final boolean restart) {
        final int displayId = mActivity.getCurrentDisplayId();
        final DesktopDisplayTarget target = displayId == android.view.Display.DEFAULT_DISPLAY
                ? DesktopDisplayTarget.phone() : DesktopRuntimeBridge.getDesktopTarget(displayId);
        final int action = restart ? R.string.action_restart_device : R.string.action_shut_down_device;
        mActivity.showDesktopDialog(host -> UiDialogs.builder(host)
                .setTitle(restart ? R.string.confirm_restart_title : R.string.confirm_shut_down_title)
                .setMessage(R.string.confirm_power_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(action, (dialog, which) -> DesktopOperations.powerOff(target, restart))
                .create());
    }

    void populateAudio(final LinearLayout parent, final int spacing) {
        mAudio.populate(parent, spacing);
    }

    void populateDisplay(final LinearLayout parent, final int spacing) {
        mUi.addControlSection(parent, R.string.system_display_section, spacing);
        addDpiControls(parent);
        mPointerSpeed.populate(parent, spacing);
        mPlatformControls.populate(parent, spacing);
    }

    void update() {
        mActivity.taskbar().updateKeyboardLayout();
        if (mPanelSubscriptions.isActive()) mPointerSpeed.refresh();
        final int displayId = mActivity.getCurrentDisplayId();
        mActivity.taskbar().updatePhoneScreen(
                isPhoneScreenOff(), DesktopScreenPolicy.isExternalDesktop(displayId), canTogglePhoneScreen(displayId));
        mActivity.taskbar().updateSystemStatus(
                MagicDeskRuntime.isFullKeyboardShortcutMode());
    }

    void togglePhoneScreen() {
        final int displayId = mActivity.getCurrentDisplayId();
        if (!canTogglePhoneScreen(displayId)) {
            return;
        }
        final boolean screenOff = !isPhoneScreenOff();
        mActivity.taskbar().setPhoneScreenActionEnabled(false);
        PhoneDisplayGuard.setScreenOff(
                screenOff, displayId,
                success -> mActivity.runOnUiThread(() -> {
                    if (mActivity.isActivityUnavailable()) {
                        return;
                    }
                    update();
                    if (!success) {
                        mActivity.setErrorStatus(
                                "PHONE-SCREEN-001",
                                mActivity.getString(R.string.status_phone_screen_failed));
                    }
                }));
    }

    private boolean canTogglePhoneScreen(final int displayId) {
        return DesktopScreenPolicy.canTogglePhoneScreen(
                DesktopScreenPolicy.canControlPhoneScreen(
                        DesktopScreenPolicy.isExternalDesktopSession(displayId, displayId),
                        DesktopRuntimeBridge.getDesktopTarget(displayId),
                        ShellAccess.isReady(),
                        PlatformDrivers.current().phoneUi().isAvailable()),
                isPhoneScreenOff(),
                DisplayPresentations.presentsOn(android.view.Display.DEFAULT_DISPLAY));
    }

    private boolean isPhoneScreenOff() {
        return PlatformDrivers.current().phoneUi()
                .isPhoneScreenOff(mActivity);
    }

    private void addDpiControls(final LinearLayout parent) {
        final int maximum = Math.max(
                DPI_MIN, DisplayMetrics.DENSITY_DEVICE_STABLE);
        final int current = clampDpi(mActivity.getResources()
                .getDisplayMetrics().densityDpi, maximum);
        final boolean enabled = ShellAccess.isReady();

        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        final TextView label = new TextView(mActivity);
        label.setText(R.string.dpi_label);
        UiAppearance.text(label, UiColor.TEXT);
        label.setTextSize(14);
        header.addView(label, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        mDpiValue = new TextView(mActivity);
        UiAppearance.text(mDpiValue, UiColor.TEXT);
        mDpiValue.setTextSize(14);
        mDpiValue.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        updateDpiValue(current);
        header.addView(mDpiValue, new LinearLayout.LayoutParams(
                dp(72), LinearLayout.LayoutParams.WRAP_CONTENT));
        parent.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        final LinearLayout adjustment = new LinearLayout(mActivity);
        adjustment.setOrientation(LinearLayout.HORIZONTAL);
        adjustment.setGravity(Gravity.CENTER_VERTICAL);

        final ImageButton decrease = dpiStepButton(
                R.drawable.ic_remove, R.string.action_dpi_decrease, enabled);
        decrease.setOnClickListener(view -> adjustDpi(-DPI_BUTTON_STEP));
        adjustment.addView(decrease, dpiStepButtonParams());

        mDpiSlider = new SeekBar(mActivity);
        UiAppearance.progress(mDpiSlider, UiColor.ACCENT);
        mDpiSlider.setContentDescription(mActivity.getString(R.string.dpi_label));
        mDpiSlider.setMin(DPI_MIN);
        mDpiSlider.setMax(maximum);
        mDpiSlider.setKeyProgressIncrement(DPI_STEP);
        mDpiSlider.setSplitTrack(false);
        mDpiSlider.setProgress(snapDpi(current, maximum));
        mDpiSlider.setEnabled(enabled);
        mDpiSlider.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(
                            final SeekBar seekBar,
                            final int progress,
                            final boolean fromUser) {
                        final int snapped = snapDpi(progress, maximum);
                        if (fromUser && progress != snapped) {
                            seekBar.setProgress(snapped);
                            return;
                        }
                        updateDpiValue(snapped);
                    }

                    @Override
                    public void onStartTrackingTouch(final SeekBar seekBar) {
                    }

                    @Override
                    public void onStopTrackingTouch(final SeekBar seekBar) {
                        final int dpi = snapDpi(
                                seekBar.getProgress(), maximum);
                        seekBar.setProgress(dpi);
                        applyDpiIfChanged(dpi);
                    }
                });
        adjustment.addView(mDpiSlider, new LinearLayout.LayoutParams(
                0, dp(DPI_BUTTON_SIZE_DP), 1));

        final ImageButton increase = dpiStepButton(
                R.drawable.ic_add, R.string.action_dpi_increase, enabled);
        increase.setOnClickListener(view -> adjustDpi(DPI_BUTTON_STEP));
        adjustment.addView(increase, dpiStepButtonParams());
        parent.addView(adjustment, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        final LinearLayout footer = new LinearLayout(mActivity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);

        final int recommendedDpi = mActivity.getRecommendedDesktopDpi();
        final int recommendedLabel = recommendedDpi
                == DesktopPreferences.SYSTEM_DESKTOP_DPI
                ? DisplayMetrics.DENSITY_DEVICE_STABLE : recommendedDpi;
        final Button defaultDpi = mUi.menuItem(
                mActivity.getString(R.string.action_dpi_recommended, recommendedLabel),
                UiColor.TEXT);
        defaultDpi.setTextSize(12);
        defaultDpi.setContentDescription(
                mActivity.getString(R.string.action_dpi_default));
        defaultDpi.setTooltipText(
                mActivity.getString(R.string.action_dpi_default));
        defaultDpi.setEnabled(enabled);
        defaultDpi.setOnClickListener(view ->
                mActivity.applyRecommendedDensity());
        footer.addView(defaultDpi, new LinearLayout.LayoutParams(0, dp(40), 1));

        final Button systemDpi = mUi.menuItem(
                R.string.action_dpi_system,
                UiColor.TEXT);
        systemDpi.setTextSize(12);
        systemDpi.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        systemDpi.setEnabled(enabled);
        systemDpi.setOnClickListener(view -> mActivity.resetDensity());
        footer.addView(systemDpi, new LinearLayout.LayoutParams(0, dp(40), 1));
        parent.addView(footer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private ImageButton dpiStepButton(
            final int drawableResId,
            final int descriptionResId,
            final boolean enabled) {
        final ImageButton button = mUi.menuIconButton(drawableResId, descriptionResId);
        button.setEnabled(enabled);
        return button;
    }

    private LinearLayout.LayoutParams dpiStepButtonParams() {
        final LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                        dp(DPI_BUTTON_SIZE_DP),
                        dp(DPI_BUTTON_SIZE_DP));
        params.setMargins(dp(2), 0, dp(2), 0);
        return params;
    }

    private void adjustDpi(final int delta) {
        final int maximum = Math.max(
                DPI_MIN, DisplayMetrics.DENSITY_DEVICE_STABLE);
        final int current = mActivity.getResources()
                .getDisplayMetrics().densityDpi;
        final int target = snapDpi(current + delta, maximum);
        if (mDpiSlider != null) {
            mDpiSlider.setProgress(target);
        }
        applyDpiIfChanged(target);
    }

    private void applyDpiIfChanged(final int dpi) {
        if (dpi != mActivity.getResources()
                .getDisplayMetrics().densityDpi) {
            mActivity.applyDensity(dpi);
        }
    }

    private void updateDpiValue(final int dpi) {
        if (mDpiValue != null) {
            mDpiValue.setText(mActivity.getString(
                    R.string.dpi_value, Integer.valueOf(dpi)));
        }
    }

    static int snapDpi(final int dpi, final int maximum) {
        return DisplayDensityPolicy.snapDpi(dpi, maximum);
    }

    private static int clampDpi(final int dpi, final int maximum) {
        return Math.max(DPI_MIN, Math.min(maximum, dpi));
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }
}
