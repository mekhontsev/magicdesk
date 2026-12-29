package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class DisplayRecordingController implements ShellAccess.StateListener {
    private static final String TAG = "MagicDeskRecording";
    private static final DisplayRecordingController INSTANCE =
            new DisplayRecordingController();

    enum State {
        IDLE,
        STARTING,
        RECORDING,
        FINALIZING
    }

    interface Listener {
        void onRecordingStateChanged(Snapshot snapshot);
    }

    static final class Snapshot {
        final State state;
        final String message;

        Snapshot(final State state, final String message) {
            this.state = state;
            this.message = message;
        }
    }

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mExecutor =
            Executors.newSingleThreadExecutor(runnable -> {
                final Thread thread = new Thread(
                        runnable, "MagicDeskDisplayRecording");
                thread.setDaemon(true);
                return thread;
            });
    private final Set<Listener> mListeners = new CopyOnWriteArraySet<>();
    private RecordingOutput mOutput;

    private Snapshot mSnapshot = new Snapshot(State.IDLE, "");
    private String mCaptureDetail;
    private long mOperationGeneration;

    private DisplayRecordingController() {
        ShellAccess.addStateListener(this);
    }

    static DisplayRecordingController get() {
        return INSTANCE;
    }

    synchronized Snapshot snapshot() {
        return mSnapshot;
    }

    void addListener(final Listener listener) {
        if (listener == null) {
            return;
        }
        mListeners.add(listener);
        final Snapshot snapshot = snapshot();
        mMainHandler.post(() -> {
            if (mListeners.contains(listener) && snapshot == snapshot()) {
                listener.onRecordingStateChanged(snapshot);
            }
        });
    }

    void removeListener(final Listener listener) {
        mListeners.remove(listener);
    }

    void toggle(final int displayId) {
        toggle(snapshot(), displayId);
    }

    void toggle(final Snapshot observed, final int displayId) {
        requestTransition(observed.state, displayId, observed);
    }

    boolean requestStart(final int displayId) {
        return requestTransition(State.IDLE, displayId, null);
    }

    boolean requestStop() {
        return requestTransition(State.RECORDING, -1, null);
    }

    private boolean requestTransition(final State operation, final int displayId, final Snapshot observed) {
        final Snapshot snapshot;
        final long generation;
        final RecordingOutput owner;
        synchronized (this) {
            if (mSnapshot.state != operation || (observed != null && mSnapshot != observed)) {
                return false;
            }
            switch (operation) {
                case IDLE:
                    mOutput = new RecordingOutput(displayId);
                    snapshot = setSnapshotLocked(
                            State.STARTING,
                            "Starting screen recording...");
                    break;
                case RECORDING:
                    snapshot = setSnapshotLocked(
                            State.FINALIZING,
                            "Finalizing recording...");
                    break;
                case STARTING:
                case FINALIZING:
                default:
                    return false;
            }
            generation = ++mOperationGeneration;
            owner = mOutput;
        }
        dispatchSnapshot(snapshot);
        switch (operation) {
            case IDLE:
                start(generation, displayId, owner);
                break;
            case RECORDING:
                stop(generation, owner);
                break;
            case STARTING:
            case FINALIZING:
            default:
                break;
        }
        return true;
    }

    @Override
    public void onShellStateChanged(final ShellAccess.Snapshot shell) {
        if (shell != null && shell.isReady()) {
            return;
        }
        final Snapshot snapshot;
        final String detail;
        synchronized (this) {
            if (mSnapshot.state == State.IDLE) {
                return;
            }
            ++mOperationGeneration;
            detail = (mCaptureDetail == null || mCaptureDetail.isEmpty())
                    ? "shell access disconnected"
                    : mCaptureDetail + ", shell access disconnected";
            mCaptureDetail = null;
            snapshot = setSnapshotLocked(
                    State.IDLE,
                    "Screen recording stopped because shell access disconnected");
        }
        CaptureDiagnostics.recordRecordingFailed(detail);
        dispatchSnapshot(snapshot);
    }

    private void start(final long generation, final int displayId, RecordingOutput owner) {
        mExecutor.execute(() -> {
            String outputPath = null;
            DesktopCaptureTarget capture = null;
            try {
                capture = DesktopCaptureTarget.resolve(displayId);
                final DisplayRecordingSettings.Values settings =
                        DisplayRecordingSettings.load(
                                MagicDeskApplication.applicationContext());
                int width = 0;
                int height = 0;
                if (settings.scalePercent
                        != DisplayRecordingSettings.DEFAULT_SCALE_PERCENT) {
                    final DisplayRecordingSettings.Dimensions source =
                            displayDimensions(capture.desktopDisplayId);
                    final DisplayRecordingSettings.Dimensions scaled =
                            DisplayRecordingSettings.scaledDimensions(
                                    source.width,
                                    source.height,
                                    settings.scalePercent);
                    width = scaled.width;
                    height = scaled.height;
                }
                outputPath = DesktopCaptureFile.RECORDING.createPath(ProfileSharedStorage.app().root).getPath();
                Log.i(TAG, "recording start requested path=" + outputPath
                        + " " + capture.diagnosticDetail()
                        + " size=" + width + "x" + height
                        + " bitrateMbps=" + settings.bitrateMbps
                        + " audioMode=" + settings.audioMode.storedValue());
                final String startedPath = ShellAccess.startDisplayRecording(
                        capture.desktopDisplayId, capture.uniqueId,
                        outputPath,
                        width,
                        height,
                        settings.bitrateMbps,
                        settings.audioMode.storedValue(),
                        owner);
                if (!outputPath.equals(startedPath)) {
                    throw new IOException(
                            "unexpected recording response: " + startedPath);
                }
                final String captureDetail = capture.diagnosticDetail()
                        + ", audioMode=" + settings.audioMode.storedValue();
                if (!publishIfCurrent(
                        generation,
                        State.STARTING,
                        State.RECORDING,
                        "Recording desktop display",
                        captureDetail)) {
                    return;
                }
                CaptureDiagnostics.recordRecordingStarted(captureDetail);
                showStatus("Screen recording started", false);
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "recording start failed path=" + outputPath, error);
                final String detail = (capture == null
                        ? "capture target unavailable"
                        : capture.diagnosticDetail())
                        + ", error=" + usefulMessage(error);
                if (!publishIfCurrent(
                        generation,
                        State.STARTING,
                        State.IDLE,
                        "Screen recording could not start",
                        null)) {
                    return;
                }
                CaptureDiagnostics.recordRecordingFailed(detail);
                CompatibilityDiagnostics.record(
                        "RECORDING-001",
                        "Could not start desktop display recording",
                        (capture == null ? "capture target unavailable"
                                : capture.diagnosticDetail())
                                + ", path=" + outputPath
                                + ", error=" + usefulMessage(error),
                        error);
                showStatus("Screen recording could not start", true);
            }
        });
    }

    private void stop(final long generation, RecordingOutput owner) {
        showStatus("Finalizing recording...", true);
        mExecutor.execute(() -> {
            try {
                final String outputPath =
                        ShellAccess.stopDisplayRecording(owner);
                DesktopCaptureFile.RECORDING.notifyGallery(MagicDeskApplication.applicationContext(), outputPath);
                final String message = "Saved to " + outputPath;
                final String captureDetail;
                synchronized (this) {
                    captureDetail = mCaptureDetail;
                }
                if (!publishIfCurrent(
                        generation,
                        State.FINALIZING,
                        State.IDLE,
                        message,
                        null)) {
                    return;
                }
                CaptureDiagnostics.recordRecordingCompleted(captureDetail);
                showStatus(message, true);
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "recording finalization failed", error);
                final String captureDetail;
                synchronized (this) {
                    captureDetail = mCaptureDetail;
                }
                if (!publishIfCurrent(
                        generation,
                        State.FINALIZING,
                        State.IDLE,
                        "Screen recording could not be saved",
                        null)) {
                    return;
                }
                CaptureDiagnostics.recordRecordingFailed(
                        (captureDetail == null ? "" : captureDetail + ", ")
                                + "error=" + usefulMessage(error));
                CompatibilityDiagnostics.record(
                        "RECORDING-002",
                        "Could not finalize desktop display recording",
                        usefulMessage(error),
                        error);
                showStatus("Screen recording could not be saved", true);
            }
        });
    }

    private boolean publishIfCurrent(
            final long generation,
            final State expectedState,
            final State state,
            final String message,
            final String captureDetail) {
        final Snapshot snapshot;
        synchronized (this) {
            if (generation != mOperationGeneration
                    || mSnapshot.state != expectedState) {
                return false;
            }
            mCaptureDetail = captureDetail;
            snapshot = setSnapshotLocked(state, message);
        }
        dispatchSnapshot(snapshot);
        return true;
    }

    private Snapshot setSnapshotLocked(
            final State state,
            final String message) {
        final Snapshot snapshot = new Snapshot(state, message);
        if (state == State.IDLE && mOutput != null) {
            mOutput.close();
            mOutput = null;
        }
        mSnapshot = snapshot;
        if (state == State.RECORDING)
            mOutput.watch(() -> requestTransition(State.RECORDING, -1, snapshot));
        return snapshot;
    }

    private void dispatchSnapshot(final Snapshot snapshot) {
        if (snapshot != snapshot()) {
            return;
        }
        MagicDeskRuntime.setOperationStatus(
                snapshot.state == State.IDLE ? null : snapshot.message);
        try {
            DesktopAutomationEventJournal.record(
                    "recording",
                    snapshot.state.name().toLowerCase(Locale.ROOT),
                    true,
                    snapshot.message,
                    new org.json.JSONObject()
                            .put("state", snapshot.state.name()
                                    .toLowerCase(Locale.ROOT))
                            .put("message", snapshot.message));
        } catch (org.json.JSONException ignored) {
            DesktopAutomationEventJournal.record(
                    "recording",
                    snapshot.state.name().toLowerCase(Locale.ROOT),
                    true,
                    snapshot.message);
        }
        mMainHandler.post(() -> {
            if (snapshot != snapshot()) {
                return;
            }
            for (final Listener listener : mListeners) {
                listener.onRecordingStateChanged(snapshot);
            }
        });
    }

    private void showStatus(final String message, final boolean longDuration) {
        mMainHandler.post(() -> DesktopRuntimeBridge.showTransientStatus(
                message, longDuration));
    }

    private static DisplayRecordingSettings.Dimensions displayDimensions(
            final int displayId) throws IOException {
        final ExternalDisplayController.DisplaySize size =
                ExternalDisplayController.getDisplaySize(displayId);
        return new DisplayRecordingSettings.Dimensions(
                size.width, size.height);
    }

    private static String usefulMessage(final Throwable error) {
        final String message = error.getMessage();
        return message == null || message.isEmpty()
                ? error.getClass().getSimpleName() : message;
    }
}
