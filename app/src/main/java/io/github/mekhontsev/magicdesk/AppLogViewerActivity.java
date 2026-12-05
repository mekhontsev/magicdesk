package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public final class AppLogViewerActivity extends Activity
        implements ShellAccess.StateListener {
    private static final String EXTRA_PACKAGE =
            "io.github.mekhontsev.magicdesk.extra.LOG_PACKAGE";
    private static final String EXTRA_LABEL =
            "io.github.mekhontsev.magicdesk.extra.LOG_LABEL";
    private static final int MAX_TRANSCRIPT_CHARS = 500_000;

    private final ExecutorService mWorker =
            Executors.newSingleThreadExecutor(runnable -> {
                final Thread thread = new Thread(
                        runnable, "MagicDeskAppLog");
                thread.setDaemon(true);
                return thread;
            });
    private final Object mPendingLock = new Object();
    private final AppLogBuffer mPending = new AppLogBuffer(MAX_TRANSCRIPT_CHARS);
    private final AtomicInteger mStreamGeneration = new AtomicInteger();
    private final Object mStreamLock = new Object();

    private EditText mOutput;
    private TextView mStatus;
    private ImageButton mToggle;
    private volatile ShellStreamHandle mStream;
    private String mPackageName;
    private String mLabel;
    private boolean mDrainScheduled;
    private boolean mPaused;
    private volatile boolean mStarting;
    private volatile boolean mDestroyed;

    static Intent createIntent(
            final Context context,
            final String packageName,
            final String label) {
        return new Intent(context, AppLogViewerActivity.class)
                .putExtra(EXTRA_PACKAGE, packageName)
                .putExtra(EXTRA_LABEL, label);
    }

    static AppLaunchTarget launchTarget() {
        return BuiltInDesktopAppCatalog.logViewerTarget();
    }

    @Override
    protected void onCreate(final Bundle state) {
        super.onCreate(state);
        mPackageName = getIntent().getStringExtra(EXTRA_PACKAGE);
        mLabel = getIntent().getStringExtra(EXTRA_LABEL);
        if (!PackageNameValidator.isSafe(mPackageName)) {
            finish();
            return;
        }
        if (mLabel == null || mLabel.isEmpty()) {
            mLabel = mPackageName;
        }
        DesktopTaskDescription.apply(this, getString(R.string.app_logs_title, mLabel),
                R.drawable.ic_magicdesk);
        BuiltInWindowRegistry.register(this);
        setContentView(createContent());
        mPaused = state != null && state.getBoolean("log_paused");
    }

    @Override
    protected void onSaveInstanceState(final Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("log_paused", mPaused);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!isFinishing()) ShellAccess.addStateListener(this);
    }

    @Override
    protected void onStop() {
        ShellAccess.removeStateListener(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        mDestroyed = true;
        closeStream();
        mWorker.shutdownNow();
        BuiltInWindowRegistry.unregister(this);
        super.onDestroy();
    }

    @Override
    public void onShellStateChanged(final ShellAccess.Snapshot snapshot) {
        runOnUiThread(() -> {
            if (mDestroyed) {
                return;
            }
            if (mPaused) {
                mStatus.setText(R.string.app_logs_stopped);
            } else if (snapshot != null && snapshot.isReady()) {
                if (mStream == null && !mStarting) {
                    startStream();
                }
            } else {
                closeStream();
                mStatus.setText(getString(
                        R.string.app_logs_unavailable,
                        snapshot == null ? "unknown" : snapshot.error));
            }
        });
    }

    private View createContent() {
        final LinearLayout page = UiToolLayout.page(this, UiColor.BACKGROUND, true);

        final LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(this);
        title.setText(getString(R.string.app_logs_title, mLabel));
        UiAppearance.text(title, UiColor.TEXT);
        title.setTextSize(17f);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mToggle = iconButton(
                R.drawable.ic_play,
                R.string.app_logs_start,
                view -> toggleStream());
        header.addView(mToggle, square());
        header.addView(iconButton(
                R.drawable.ic_clear_output,
                R.string.console_clear,
                view -> clearOutput()), square());
        header.addView(iconButton(
                R.drawable.ic_file_copy,
                R.string.console_copy_output,
                view -> copyOutput()), square());
        page.addView(header);

        mStatus = new TextView(this);
        UiAppearance.text(mStatus, UiColor.ACCENT);
        mStatus.setTextSize(12f);
        mStatus.setTypeface(Typeface.MONOSPACE);
        page.addView(mStatus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));

        mOutput = new EditText(this);
        UiAppearance.text(mOutput, UiColor.TEXT);
        mOutput.setTextSize(11f);
        mOutput.setTypeface(Typeface.MONOSPACE);
        mOutput.setGravity(Gravity.TOP | Gravity.START);
        mOutput.setKeyListener(null);
        mOutput.setTextIsSelectable(true);
        mOutput.setCursorVisible(false);
        mOutput.setShowSoftInputOnFocus(false);
        mOutput.setPadding(dp(8), dp(6), dp(8), dp(6));
        mOutput.setBackground(rounded(UiColor.SURFACE, dp(6)));
        page.addView(mOutput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private void toggleStream() {
        if (mStream != null || mStarting) {
            mPaused = true;
            closeStream();
            mStatus.setText(R.string.app_logs_stopped);
        } else {
            mPaused = false;
            onShellStateChanged(ShellAccess.currentSnapshot());
        }
    }

    private void startStream() {
        if (mDestroyed || mStarting || mStream != null
                || !ShellAccess.isReady()) {
            return;
        }
        mStarting = true;
        updateToggle();
        final int generation = mStreamGeneration.incrementAndGet();
        mStatus.setText(R.string.app_logs_starting);
        mWorker.execute(() -> {
            try {
                final int uid = packageUid();
                try (ShellStreamHandle stream = ShellAccess.openOwnedStream(
                        "exec /system/bin/logcat --uid=" + uid
                                + " -v threadtime")) {
                    synchronized (mStreamLock) {
                        if (mDestroyed
                                || generation != mStreamGeneration.get()) {
                            return;
                        }
                        mStream = stream;
                        mStarting = false;
                    }
                    runOnUiThread(() -> {
                        if (mDestroyed
                                || generation != mStreamGeneration.get()
                                || mStream != stream) {
                            return;
                        }
                        updateToggle();
                        mStatus.setText(getString(
                                R.string.app_logs_streaming,
                                mPackageName,
                                uid));
                    });
                    readStream(stream);
                }
            } catch (IOException | RuntimeException error) {
                runOnUiThread(() -> {
                    if (generation != mStreamGeneration.get()) {
                        return;
                    }
                    mStarting = false;
                    updateToggle();
                    if (!mDestroyed) {
                        mStatus.setText(getString(
                                R.string.app_logs_unavailable,
                                ShellAccess.usefulMessage(error)));
                    }
                });
            }
        });
    }

    private int packageUid() throws IOException {
        try {
            final ApplicationInfo info = getPackageManager()
                    .getApplicationInfo(mPackageName, 0);
            return info.uid;
        } catch (PackageManager.NameNotFoundException error) {
            throw new IOException("package is no longer installed", error);
        }
    }

    private void readStream(final ShellStreamHandle stream)
            throws IOException {
        try (InputStreamReader reader = new InputStreamReader(
                stream.inputStream(), StandardCharsets.UTF_8)) {
            final char[] chunk = new char[8192];
            int count;
            while (!mDestroyed
                    && stream == mStream
                    && (count = reader.read(chunk)) != -1) {
                enqueue(stream, chunk, count);
            }
        } catch (IOException error) {
            if (!mDestroyed && stream == mStream) {
                throw error;
            }
        } finally {
            runOnUiThread(() -> {
                if (mStream == stream) {
                    mStream = null;
                    mStarting = false;
                    updateToggle();
                    if (!mDestroyed) {
                        mStatus.setText(R.string.app_logs_stopped);
                    }
                }
            });
        }
    }

    private void enqueue(final ShellStreamHandle stream, final char[] chunk, final int count) {
        synchronized (mPendingLock) {
            if (mDestroyed || stream != mStream || count == 0) return;
            mPending.append(chunk, count);
            if (mDrainScheduled) {
                return;
            }
            mDrainScheduled = true;
        }
        mOutput.post(this::drainPending);
    }

    private void clearOutput() {
        synchronized (mPendingLock) {
            mPending.clear();
        }
        mOutput.setText("");
    }

    private void drainPending() {
        final String text;
        synchronized (mPendingLock) {
            text = mPending.drain();
            mDrainScheduled = false;
        }
        if (mDestroyed || text.isEmpty()) {
            return;
        }
        mOutput.append(text);
        final var output = mOutput.getText();
        final int cut = AppLogBuffer.displayCut(output, MAX_TRANSCRIPT_CHARS);
        if (cut > 0) output.delete(0, cut);
        mOutput.setSelection(mOutput.length());
    }

    private void closeStream() {
        final ShellStreamHandle stream;
        synchronized (mStreamLock) {
            mStreamGeneration.incrementAndGet();
            stream = mStream;
            mStream = null;
            mStarting = false;
        }
        if (stream != null) {
            stream.close();
        }
        updateToggle();
    }

    private void updateToggle() {
        if (mToggle == null) {
            return;
        }
        final boolean running = mStream != null || mStarting;
        mToggle.setImageResource(running
                ? R.drawable.ic_pause
                : R.drawable.ic_play);
        mToggle.setContentDescription(getString(running
                ? R.string.app_logs_stop : R.string.app_logs_start));
        mToggle.setTooltipText(mToggle.getContentDescription());
    }

    private void copyOutput() {
        final AndroidClipboardGateway.OperationResult copied =
                AndroidClipboardGateway.get(this).writeText(
                        "MagicDesk app logs", mOutput.getText(), false);
        if (!copied.successful) {
            return;
        }
        Toast.makeText(this, R.string.console_copied,
                Toast.LENGTH_SHORT).show();
    }

    private ImageButton iconButton(
            final int drawable,
            final int description,
            final View.OnClickListener listener) {
        final ImageButton button = new ImageButton(this);
        button.setImageResource(drawable);
        UiAppearance.imageStates(button, UiColor.TEXT);
        button.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        button.setPadding(dp(10), dp(10), dp(10), dp(10));
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setContentDescription(getString(description));
        button.setTooltipText(getString(description));
        button.setOnClickListener(listener);
        return button;
    }

    private LinearLayout.LayoutParams square() {
        return new LinearLayout.LayoutParams(dp(44), dp(44));
    }

    private GradientDrawable rounded(final UiColor color, final int radius) {
        return new DesktopUiFactory(this).rounded(color, radius, UiColor.TRANSPARENT);
    }

    private int dp(final int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
