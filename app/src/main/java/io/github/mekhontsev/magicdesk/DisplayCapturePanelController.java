package io.github.mekhontsev.magicdesk;

import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.LinkedHashMap;
import java.util.Map;

final class DisplayCapturePanelController implements View.OnAttachStateChangeListener {
    private static final int ACTION_HEIGHT_DP = 48;
    private static final int STEP_BUTTON_SIZE_DP = 40;
    private static final int[] SCALE_OPTIONS = {100, 75, 50};

    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private final Map<Integer, Button> mScaleButtons = new LinkedHashMap<>();
    private final Map<RecordingAudioMode, Button> mAudioModeButtons =
            new LinkedHashMap<>();

    private Button mRecordAction;
    private Button mScreenshotAction;
    private Button mResetAction;
    private Button mBitrateDecrease;
    private Button mBitrateIncrease;
    private SeekBar mBitrateSlider;
    private TextView mBitrateValue;
    private TextView mOutputSize;
    private TextView mStatus;
    private DisplayRecordingSettings.Values mSettings;
    private final UiSubscriptions mObservation = new UiSubscriptions();

    DisplayCapturePanelController(
            final DesktopShellActivity activity,
            final DesktopUiFactory ui) {
        mActivity = activity;
        mUi = ui;
        mSettings = DisplayRecordingSettings.load(activity);
    }

    @Override public void onViewAttachedToWindow(View view) {
        mObservation.start(scope -> {
            final var recording = DisplayRecordingController.get();
            final DisplayRecordingController.Listener listener = snapshot -> {
                if (scope.isActive()) updateRecordingState(snapshot);
            };
            scope.acquire(() -> recording.addListener(listener), () -> recording.removeListener(listener));
        });
    }

    @Override public void onViewDetachedFromWindow(View view) {
        mObservation.stop();
    }

    void populate(final LinearLayout parent, final int spacing) {
        addHeader(parent);
        addActions(parent, spacing);
        addAudioMode(parent, spacing);
        addResolution(parent, spacing);
        addBitrate(parent, spacing);

        mStatus = new TextView(mActivity);
        UiAppearance.text(mStatus, UiColor.MUTED);
        mStatus.setTextSize(13);
        final LinearLayout.LayoutParams statusParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        statusParams.setMargins(0, spacing, 0, 0);
        parent.addView(mStatus, statusParams);

        updateSettingsUi();
        updateRecordingState(DisplayRecordingController.get().snapshot());
        parent.addOnAttachStateChangeListener(this);
        if (parent.isAttachedToWindow()) onViewAttachedToWindow(parent);
    }

    private void addHeader(final LinearLayout parent) {
        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        final TextView title = mUi.sectionTitle(R.string.section_capture);
        header.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        mResetAction = mUi.smallButton(
                R.string.action_reset,
                UiColor.SURFACE);
        mResetAction.setOnClickListener(view -> resetSettings());
        header.addView(mResetAction, new LinearLayout.LayoutParams(
                dp(88), dp(STEP_BUTTON_SIZE_DP)));
        parent.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void addActions(
            final LinearLayout parent,
            final int spacing) {
        final GridLayout actions = new GridLayout(mActivity);
        actions.setColumnCount(2);

        mScreenshotAction = mUi.actionButton(
                R.string.action_screenshot,
                UiColor.ACCENT);
        mScreenshotAction.setOnClickListener(view ->
                mActivity.captureDesktopScreenshot());
        mActivity.registerAutomationUiElement(mScreenshotAction, "capture.screenshot", "button",
                mScreenshotAction.getText());
        addGridButton(actions, mScreenshotAction, 2);

        mRecordAction = mUi.actionButton(
                R.string.action_record_screen,
                UiColor.DANGER);
        mRecordAction.setOnClickListener(view ->
                mActivity.toggleDesktopRecording());
        addGridButton(actions, mRecordAction, 2);

        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, spacing, 0, 0);
        parent.addView(actions, params);
    }

    private void addResolution(
            final LinearLayout parent,
            final int spacing) {
        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        final TextView label = new TextView(mActivity);
        label.setText(R.string.recording_resolution);
        UiAppearance.text(label, UiColor.TEXT);
        label.setTextSize(14);
        header.addView(label, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        mOutputSize = new TextView(mActivity);
        UiAppearance.text(mOutputSize, UiColor.MUTED);
        mOutputSize.setTextSize(13);
        mOutputSize.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        header.addView(mOutputSize, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        final LinearLayout.LayoutParams headerParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        headerParams.setMargins(0, spacing, 0, 0);
        parent.addView(header, headerParams);

        final GridLayout scales = new GridLayout(mActivity);
        scales.setColumnCount(SCALE_OPTIONS.length);
        for (final int scale : SCALE_OPTIONS) {
            final Button button = mUi.actionButton(
                    mActivity.getString(
                            R.string.recording_scale_value,
                            Integer.valueOf(scale)),
                    UiColor.SURFACE);
            button.setOnClickListener(view -> setScale(scale));
            mScaleButtons.put(Integer.valueOf(scale), button);
            addGridButton(scales, button, SCALE_OPTIONS.length);
        }
        parent.addView(scales, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void addAudioMode(
            final LinearLayout parent,
            final int spacing) {
        final TextView label = new TextView(mActivity);
        label.setText(R.string.recording_audio);
        UiAppearance.text(label, UiColor.TEXT);
        label.setTextSize(14);
        final LinearLayout.LayoutParams labelParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        labelParams.setMargins(0, spacing, 0, 0);
        parent.addView(label, labelParams);

        final GridLayout modes = new GridLayout(mActivity);
        modes.setColumnCount(3);
        addAudioModeButton(
                modes,
                R.string.recording_audio_auto,
                RecordingAudioMode.AUTO);
        addAudioModeButton(
                modes,
                R.string.recording_audio_microphone,
                RecordingAudioMode.MICROPHONE);
        addAudioModeButton(
                modes,
                R.string.recording_audio_none,
                RecordingAudioMode.NONE);
        parent.addView(modes, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void addAudioModeButton(
            final GridLayout grid,
            final int textResId,
            final RecordingAudioMode mode) {
        final Button button = mUi.actionButton(
                textResId, UiColor.SURFACE);
        button.setOnClickListener(view -> setAudioMode(mode));
        mAudioModeButtons.put(mode, button);
        addGridButton(grid, button, 3);
    }

    private void addBitrate(
            final LinearLayout parent,
            final int spacing) {
        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        final TextView label = new TextView(mActivity);
        label.setText(R.string.recording_bitrate);
        UiAppearance.text(label, UiColor.TEXT);
        label.setTextSize(14);
        header.addView(label, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        mBitrateValue = new TextView(mActivity);
        UiAppearance.text(mBitrateValue, UiColor.TEXT);
        mBitrateValue.setTextSize(14);
        mBitrateValue.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        header.addView(mBitrateValue, new LinearLayout.LayoutParams(
                dp(96), LinearLayout.LayoutParams.WRAP_CONTENT));

        final LinearLayout.LayoutParams headerParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        headerParams.setMargins(0, spacing, 0, 0);
        parent.addView(header, headerParams);

        final LinearLayout adjustment = new LinearLayout(mActivity);
        adjustment.setOrientation(LinearLayout.HORIZONTAL);
        adjustment.setGravity(Gravity.CENTER_VERTICAL);

        mBitrateDecrease = stepButton(
                "-", R.string.action_bitrate_decrease);
        mBitrateDecrease.setOnClickListener(view -> adjustBitrate(-1));
        adjustment.addView(mBitrateDecrease, stepButtonParams());

        mBitrateSlider = new SeekBar(mActivity);
        UiAppearance.progress(mBitrateSlider, UiColor.ACCENT);
        mBitrateSlider.setMin(DisplayRecordingSettings.MIN_BITRATE_MBPS);
        mBitrateSlider.setMax(DisplayRecordingSettings.MAX_BITRATE_MBPS);
        mBitrateSlider.setKeyProgressIncrement(1);
        mBitrateSlider.setProgress(mSettings.bitrateMbps);
        mBitrateSlider.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(
                            final SeekBar seekBar,
                            final int progress,
                            final boolean fromUser) {
                        if (fromUser) {
                            setBitrate(progress);
                        } else {
                            updateBitrateValue(progress);
                        }
                    }

                    @Override
                    public void onStartTrackingTouch(final SeekBar seekBar) {
                    }

                    @Override
                    public void onStopTrackingTouch(final SeekBar seekBar) {
                    }
                });
        adjustment.addView(mBitrateSlider, new LinearLayout.LayoutParams(
                0, dp(STEP_BUTTON_SIZE_DP), 1));

        mBitrateIncrease = stepButton(
                "+", R.string.action_bitrate_increase);
        mBitrateIncrease.setOnClickListener(view -> adjustBitrate(1));
        adjustment.addView(mBitrateIncrease, stepButtonParams());
        parent.addView(adjustment, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void setScale(final int scalePercent) {
        DisplayRecordingSettings.saveScale(mActivity, scalePercent);
        mSettings = DisplayRecordingSettings.load(mActivity);
        updateSettingsUi();
    }

    private void setBitrate(final int bitrateMbps) {
        DisplayRecordingSettings.saveBitrate(mActivity, bitrateMbps);
        mSettings = DisplayRecordingSettings.load(mActivity);
        updateSettingsUi();
    }

    private void setAudioMode(final RecordingAudioMode audioMode) {
        DisplayRecordingSettings.saveAudioMode(mActivity, audioMode);
        mSettings = DisplayRecordingSettings.load(mActivity);
        updateSettingsUi();
    }

    private void adjustBitrate(final int delta) {
        setBitrate(mSettings.bitrateMbps + delta);
    }

    private void resetSettings() {
        DisplayRecordingSettings.reset(mActivity);
        mSettings = DisplayRecordingSettings.load(mActivity);
        updateSettingsUi();
    }

    private void updateSettingsUi() {
        for (final Map.Entry<RecordingAudioMode, Button> entry
                : mAudioModeButtons.entrySet()) {
            final boolean selected = entry.getKey() == mSettings.audioMode;
            entry.getValue().setAlpha(selected ? 1f : 0.72f);
            entry.getValue().setBackground(mUi.rounded(
                    UiColor.SURFACE,
                    dp(10),
                    selected
                            ? UiColor.ACCENT
                            : UiColor.SURFACE));
        }
        for (final Map.Entry<Integer, Button> entry
                : mScaleButtons.entrySet()) {
            final boolean selected = entry.getKey().intValue()
                    == mSettings.scalePercent;
            entry.getValue().setBackground(mUi.rounded(
                    UiColor.SURFACE,
                    dp(10),
                    selected
                            ? UiColor.ACCENT
                            : UiColor.SURFACE));
        }
        if (mBitrateSlider != null
                && mBitrateSlider.getProgress() != mSettings.bitrateMbps) {
            mBitrateSlider.setProgress(mSettings.bitrateMbps);
        }
        updateBitrateValue(mSettings.bitrateMbps);
        updateOutputSize();
    }

    private void updateOutputSize() {
        if (mOutputSize == null) {
            return;
        }
        final DisplayRecordingSettings.Dimensions source =
                currentDisplayDimensions();
        if (source == null) {
            mOutputSize.setText(R.string.recording_display_unavailable);
            return;
        }
        final DisplayRecordingSettings.Dimensions output =
                DisplayRecordingSettings.scaledDimensions(
                        source.width,
                        source.height,
                        mSettings.scalePercent);
        mOutputSize.setText(mActivity.getString(
                R.string.recording_output_size,
                Integer.valueOf(output.width),
                Integer.valueOf(output.height)));
    }

    private void updateBitrateValue(final int bitrateMbps) {
        if (mBitrateValue != null) {
            mBitrateValue.setText(mActivity.getString(
                    R.string.recording_bitrate_value,
                    Integer.valueOf(bitrateMbps)));
        }
    }

    private void updateRecordingState(
            final DisplayRecordingController.Snapshot snapshot) {
        if (mRecordAction == null) {
            return;
        }
        final int label;
        switch (snapshot.state) {
            case STARTING:
                label = R.string.action_recording_starting;
                break;
            case RECORDING:
                label = R.string.action_stop_recording;
                break;
            case FINALIZING:
                label = R.string.action_recording_finalizing;
                break;
            case IDLE:
            default:
                label = R.string.action_record_screen;
                break;
        }
        mRecordAction.setText(label);
        mActivity.registerAutomationUiElement(mRecordAction, "capture.record", "button", mRecordAction.getText());
        final boolean shellReady = ShellAccess.isReady();
        mRecordAction.setEnabled(
                shellReady
                        && (snapshot.state == DisplayRecordingController.State.IDLE
                        || snapshot.state
                                == DisplayRecordingController.State.RECORDING));
        final boolean settingsEnabled =
                shellReady
                        && snapshot.state
                                == DisplayRecordingController.State.IDLE;
        if (mScreenshotAction != null) {
            mScreenshotAction.setEnabled(shellReady);
        }
        if (mResetAction != null) {
            mResetAction.setEnabled(settingsEnabled);
        }
        if (mBitrateSlider != null) {
            mBitrateSlider.setEnabled(settingsEnabled);
        }
        if (mBitrateDecrease != null) {
            mBitrateDecrease.setEnabled(settingsEnabled);
        }
        if (mBitrateIncrease != null) {
            mBitrateIncrease.setEnabled(settingsEnabled);
        }
        for (final Button button : mScaleButtons.values()) {
            button.setEnabled(settingsEnabled);
        }
        for (final Button button : mAudioModeButtons.values()) {
            button.setEnabled(settingsEnabled);
        }
        if (mStatus != null) {
            mStatus.setText(snapshot.message);
        }
    }

    private Button stepButton(
            final String text,
            final int descriptionResId) {
        final Button button = mUi.smallButton(
                text, UiColor.SURFACE);
        button.setTextSize(16);
        button.setContentDescription(mActivity.getString(descriptionResId));
        button.setTooltipText(mActivity.getString(descriptionResId));
        return button;
    }

    private LinearLayout.LayoutParams stepButtonParams() {
        final LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                        dp(STEP_BUTTON_SIZE_DP),
                        dp(STEP_BUTTON_SIZE_DP));
        params.setMargins(dp(2), 0, dp(2), 0);
        return params;
    }

    private void addGridButton(
            final GridLayout grid,
            final Button button,
            final int columnCount) {
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        final GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = dp(ACTION_HEIGHT_DP);
        params.columnSpec = GridLayout.spec(
                GridLayout.UNDEFINED, 1f / columnCount);
        params.setMargins(dp(3), dp(3), dp(3), dp(3));
        grid.addView(button, params);
    }

    private DisplayRecordingSettings.Dimensions currentDisplayDimensions() {
        final DisplayMetrics metrics = mActivity.getResources()
                .getDisplayMetrics();
        return metrics.widthPixels > 0 && metrics.heightPixels > 0
                ? new DisplayRecordingSettings.Dimensions(
                        metrics.widthPixels, metrics.heightPixels)
                : null;
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }
}
