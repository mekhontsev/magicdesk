package io.github.mekhontsev.magicdesk;

import android.provider.Settings;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.IOException;

final class PointerSpeedPanelController {
    private static final String POINTER_SPEED = "pointer_speed";
    private static final int MIN_SPEED = -7;
    private static final int MAX_SPEED = 7;

    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private UiSubscriptions.Scope mScope;
    private SeekBar mSlider;
    private TextView mValue;
    private boolean mTracking;
    private boolean mWritePending;

    PointerSpeedPanelController(
            final DesktopShellActivity activity,
            final DesktopUiFactory ui) {
        mActivity = activity;
        mUi = ui;
    }

    void observe(UiSubscriptions.Scope scope) {
        scope.observe(mActivity.getContentResolver(), this::refresh, Settings.System.getUriFor(POINTER_SPEED));
        mScope = scope;
    }

    void populate(final LinearLayout parent, final int spacing) {
        mUi.addControlSection(parent, R.string.hardware_input_section, spacing);

        final LinearLayout row = new LinearLayout(mActivity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        final TextView label = new TextView(mActivity);
        label.setText(R.string.pointer_speed);
        UiAppearance.text(label, UiColor.TEXT);
        label.setTextSize(13);
        row.addView(label, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        mSlider = new SeekBar(mActivity);
        UiAppearance.progress(mSlider, UiColor.ACCENT);
        mSlider.setContentDescription(mActivity.getString(R.string.pointer_speed));
        mSlider.setMin(MIN_SPEED);
        mSlider.setMax(MAX_SPEED);
        mSlider.setKeyProgressIncrement(1);
        mSlider.setSplitTrack(false);
        mSlider.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(
                            final SeekBar seekBar,
                            final int progress,
                            final boolean fromUser) {
                        updateValue(progress);
                        if (fromUser && !mTracking) {
                            apply(progress);
                        }
                    }

                    @Override
                    public void onStartTrackingTouch(final SeekBar seekBar) {
                        mTracking = true;
                    }

                    @Override
                    public void onStopTrackingTouch(final SeekBar seekBar) {
                        mTracking = false;
                        apply(seekBar.getProgress());
                    }
                });
        mValue = new TextView(mActivity);
        UiAppearance.text(mValue, UiColor.MUTED);
        mValue.setTextSize(13);
        mValue.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        row.addView(mValue, new LinearLayout.LayoutParams(
                dp(32), LinearLayout.LayoutParams.WRAP_CONTENT));

        parent.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        parent.addView(mSlider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(40)));
        refresh();
    }

    void refresh() {
        if (mSlider == null) {
            return;
        }
        if (!mTracking && !mWritePending) {
            mSlider.setProgress(readSpeed());
        }
        mSlider.setEnabled(ShellAccess.isReady() && !mWritePending);
        updateValue(mSlider.getProgress());
    }

    private void apply(final int speed) {
        final var owner = mScope;
        if (owner == null || !owner.isActive()) return;
        if (!ShellAccess.isReady() || mWritePending) {
            refresh();
            return;
        }
        final int value = clamp(speed);
        if (value == readSpeed()) {
            return;
        }
        mWritePending = true;
        refresh();
        try {
            DesktopOperations.executeSerialized(() -> {
                try {
                    ShellAccess.run("/system/bin/settings put system " + POINTER_SPEED + " " + value);
                } catch (IOException | RuntimeException error) {
                    mActivity.runOnUiThread(() -> finishWrite(owner, error));
                    return;
                }
                mActivity.runOnUiThread(() -> finishWrite(owner, null));
            });
        } catch (java.util.concurrent.RejectedExecutionException error) {
            finishWrite(owner, error);
        }
    }

    private void finishWrite(UiSubscriptions.Scope owner, Throwable error) {
        mWritePending = false;
        if (!mScope.isActive() || mActivity.isActivityUnavailable()) return;
        refresh();
        if (error != null && mScope == owner) mActivity.setErrorStatus("INPUT-POINTER-001",
                mActivity.getString(R.string.status_pointer_speed_failed) + ": " + ShellAccess.usefulMessage(error));
    }

    private int readSpeed() {
        return clamp(Settings.System.getInt(
                mActivity.getContentResolver(), POINTER_SPEED, 0));
    }

    private void updateValue(final int speed) {
        if (mValue != null) {
            mValue.setText(mActivity.getString(
                    R.string.pointer_speed_value, Integer.valueOf(speed)));
        }
    }

    private static int clamp(final int speed) {
        return Math.max(MIN_SPEED, Math.min(MAX_SPEED, speed));
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }
}
