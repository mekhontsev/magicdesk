package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.media.MediaRecorder;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

final class ShellDisplayRecordingSession implements AutoCloseable {
    private static final String TAG = "MagicDeskRecording";
    private static final String TEMP_DIRECTORY = ".recording";
    private static final long HELPER_EXIT_TIMEOUT_SECONDS = 10L;
    private static final long VIDEO_START_TIMEOUT_MILLIS = 3_000L;
    private static final int MAX_CAPTURE_DIMENSION = 8_192;
    private static final int MIN_BITRATE_MBPS = 1;
    private static final int MAX_BITRATE_MBPS = 100;

    private enum State {
        IDLE,
        RECORDING,
        FINALIZING
    }

    private final Context mContext;
    private State mState = State.IDLE;
    private Process mVideoProcess;
    private LogicalDisplayRecording mLogicalVideo;
    private PlatformAudioCaptureDriver.Recorder mAudioRecorder;
    private IBinder mOwnerToken;
    private IBinder.DeathRecipient mOwnerDeath;
    private String mOutputPath;
    private String mVideoPath;
    private String mAudioPath;
    private String mMuxPath;
    private String mVideoLogPath;
    private long mVideoStartedNanos;
    private long mAudioStartedNanos;
    private boolean mAudioUsable;
    private String mAudioKind = "none";

    ShellDisplayRecordingSession(final Context context) {
        mContext = context;
    }

    synchronized String start(
            final int displayId, final String uniqueId,
            final String outputPath,
            final int width,
            final int height,
            final int bitrateMbps,
            final String audioModeValue,
            final IRecordingOutput ownerToken) {
        if (mState != State.IDLE) {
            throw new IllegalStateException("display recording is already active");
        }
        if (ownerToken == null) {
            throw new IllegalArgumentException("missing recording owner token");
        }
        if (displayId < 0 || uniqueId == null || uniqueId.isEmpty())
            throw new IllegalArgumentException("missing recording display");
        validateVideoOptions(width, height, bitrateMbps);
        final RecordingAudioMode audioMode =
                RecordingAudioMode.fromStoredValue(audioModeValue);
        final String validatedOutput = DesktopCaptureFile.RECORDING.requirePath(
                ProfileSharedStorage.forClient(mContext).root, outputPath);
        preparePaths(validatedOutput);
        try {
            prepareOutputDirectory();
            linkOwner(ownerToken.asBinder());
            var source = LogicalDisplayRecording.requireDisplay(mContext, displayId, uniqueId);
            startAudio(audioMode);
            if (uniqueId.startsWith("local:")) {
                startVideo(DisplayCaptureSource.physicalIdFromSystem(uniqueId), width, height, bitrateMbps);
            } else {
                mLogicalVideo = new LogicalDisplayRecording();
                mLogicalVideo.start(mContext, source, mVideoPath, width, height, bitrateMbps, ownerToken);
                mVideoStartedNanos = awaitVideoOutput();
            }
            if (mVideoProcess != null && !mVideoProcess.isAlive()) {
                throw new IOException("screenrecord stopped during startup: "
                        + readVideoLog());
            }
            mState = State.RECORDING;
            Log.i(TAG, "recording started display=" + displayId
                    + " audio=" + (mAudioUsable ? mAudioKind : "none")
                    + (mAudioUsable ? " videoOffsetUs="
                            + Math.max(0L, (mVideoStartedNanos
                                    - mAudioStartedNanos) / 1_000L) : "")
                    + " size=" + (width == 0
                            ? "native" : width + "x" + height)
                    + " bitrateMbps=" + bitrateMbps
                    + " output=" + mOutputPath);
            return mOutputPath;
        } catch (IOException | RemoteException | RuntimeException error) {
            cleanupAfterFailure();
            throw new IllegalStateException(
                    "cannot start display recording: " + usefulMessage(error),
                    error);
        }
    }

    synchronized String stop(final IBinder ownerToken) {
        if (mState == State.IDLE) {
            throw new IllegalStateException("display recording is not active");
        }
        if (ownerToken == null || !ownerToken.equals(mOwnerToken)) {
            throw new SecurityException("display recording owner mismatch");
        }
        mState = State.FINALIZING;
        try {
            stopCapture();
            validateCaptureFiles();
            publishCapture();
            Log.i(TAG, "recording saved audio="
                    + (mAudioUsable ? mAudioKind : "none")
                    + " output=" + mOutputPath);
            return mOutputPath;
        } catch (IOException | ErrnoException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot finalize display recording: "
                            + usefulMessage(error),
                    error);
        } finally {
            reset();
        }
    }

    @Override
    public synchronized void close() {
        if (mState == State.IDLE) {
            return;
        }
        try {
            stop(mOwnerToken);
        } catch (RuntimeException error) {
            Log.w(TAG, "recording cleanup failed", error);
        }
    }

    static File helper(final Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, "libmagicdesk_screenrecord.so");
    }

    private void startVideo(
            final String physicalDisplayId,
            final int width,
            final int height,
            final int bitrateMbps) throws IOException {
        final var args = new java.util.ArrayList<>(java.util.List.of(
                helper(mContext).getPath(),
                "--display-id", physicalDisplayId));
        if (width != 0) java.util.Collections.addAll(args, "--size", width + "x" + height);
        java.util.Collections.addAll(args, "--bit-rate", bitrateMbps + "M", "--time-limit", "0", mVideoPath);
        final ProcessBuilder builder = new ProcessBuilder(args);
        builder.redirectErrorStream(true);
        builder.redirectOutput(new File(mVideoLogPath));
        mVideoProcess = builder.start();
        mVideoStartedNanos = awaitVideoOutput();
    }

    private void startAudio(final RecordingAudioMode audioMode)
            throws IOException {
        switch (audioMode) {
            case NONE:
                Log.i(TAG, "audio disabled by recording settings");
                return;
            case MICROPHONE:
                mAudioRecorder = new MediaRecorderAudioRecorder(
                        mContext,
                        mAudioPath,
                        MediaRecorder.AudioSource.MIC);
                mAudioRecorder.start();
                markAudioStarted("microphone");
                return;
            case AUTO:
            default:
                startOptionalInternalAudio();
                return;
        }
    }

    private void startOptionalInternalAudio() {
        final PlatformAudioCaptureDriver driver =
                PlatformDrivers.current().audioCapture();
        if (!driver.isAvailable()) {
            Log.i(TAG, "internal audio disabled: "
                    + driver.capabilityDescription());
            return;
        }
        try {
            mAudioRecorder = driver.createRecorder(mContext, mAudioPath);
            mAudioRecorder.start();
            markAudioStarted("internal");
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "internal audio unavailable; recording video only",
                    error);
            closeAudioAfterFailure();
        }
    }

    private void markAudioStarted(final String kind) {
        mAudioStartedNanos = SystemClock.elapsedRealtimeNanos();
        mAudioUsable = true;
        mAudioKind = kind;
    }

    private void stopCapture() throws IOException {
        try {
            if (mAudioRecorder != null) {
                mAudioRecorder.stop();
            }
        } catch (RuntimeException error) {
            mAudioUsable = false;
            Log.w(TAG, "audio could not be finalized; saving video only",
                    error);
        }
        if (mLogicalVideo != null) {
            mLogicalVideo.stop();
            return;
        }
        final Process process = mVideoProcess;
        if (process == null) throw new IOException("recording process is missing");
        try {
            process.getOutputStream().close();
            // EVENT_WAIT: helper reaped its child; a broken helper must not block Binder shutdown.
            if (!process.waitFor(HELPER_EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                throw new IOException("recording helper did not exit");
            int code = process.exitValue();
            if (code != 0) throw new IOException("screenrecord exited " + code + ": " + readVideoLog());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("screenrecord stop was interrupted", error);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private void validateCaptureFiles() throws IOException {
        if (!new File(mVideoPath).isFile()
                || new File(mVideoPath).length() == 0L) {
            throw new IOException("screenrecord produced no video: "
                    + readVideoLog());
        }
        if (mAudioUsable
                && (!new File(mAudioPath).isFile()
                        || new File(mAudioPath).length() == 0L)) {
            mAudioUsable = false;
            Log.w(TAG, "audio recorder produced no audio; "
                    + "saving video only");
        }
    }

    private void publishCapture() throws IOException, ErrnoException {
        if (mAudioUsable) {
            try {
                MediaTrackMuxer.mux(
                        mVideoPath,
                        mAudioPath,
                        mMuxPath,
                        mVideoStartedNanos,
                        mAudioStartedNanos);
                Os.chmod(mMuxPath, 0664);
                Os.rename(mMuxPath, mOutputPath);
                return;
            } catch (IOException | RuntimeException error) {
                mAudioUsable = false;
                deleteIfPresent(mMuxPath);
                Log.w(TAG, "audio could not be muxed; "
                        + "saving video only", error);
            }
        }
        Os.chmod(mVideoPath, 0664);
        Os.rename(mVideoPath, mOutputPath);
    }

    private void closeAudioAfterFailure() {
        final PlatformAudioCaptureDriver.Recorder recorder = mAudioRecorder;
        mAudioRecorder = null;
        mAudioUsable = false;
        mAudioStartedNanos = 0L;
        mAudioKind = "none";
        if (recorder == null) {
            return;
        }
        try {
            recorder.close();
        } catch (RuntimeException ignored) {
            // The original audio startup error is more useful.
        }
    }

    private void preparePaths(final String outputPath) {
        mOutputPath = outputPath;
        final File output = new File(outputPath);
        final File temporaryDirectory = new File(
                output.getParentFile(), TEMP_DIRECTORY);
        final String name = output.getName();
        mVideoPath = new File(
                temporaryDirectory, name + ".video.mp4").getPath();
        mAudioPath = new File(
                temporaryDirectory, name + ".audio.mp4").getPath();
        mMuxPath = new File(
                temporaryDirectory, name + ".finalizing.mp4").getPath();
        mVideoLogPath = new File(
                temporaryDirectory, name + ".screenrecord.log").getPath();
    }

    private void prepareOutputDirectory() throws IOException {
        final File directory = new File(mOutputPath).getParentFile();
        if (directory == null
                || (!directory.isDirectory() && !directory.mkdirs())) {
            throw new IOException("cannot create recording directory");
        }
        final File temporaryDirectory = new File(directory, TEMP_DIRECTORY);
        final File noMedia = new File(temporaryDirectory, ".nomedia");
        if ((!temporaryDirectory.isDirectory()
                && !temporaryDirectory.mkdirs())
                || (!noMedia.isFile() && !noMedia.createNewFile())) {
            throw new IOException("cannot create recording workspace");
        }
        deleteTemporaryFiles();
    }

    private void linkOwner(final IBinder ownerToken) throws RemoteException {
        final IBinder.DeathRecipient death = () -> {
            final Thread cleanup = new Thread(
                    () -> stopAfterOwnerDeath(ownerToken),
                    "MagicDeskRecordingCleanup");
            cleanup.start();
        };
        ownerToken.linkToDeath(death, 0);
        mOwnerToken = ownerToken;
        mOwnerDeath = death;
    }

    private void stopAfterOwnerDeath(final IBinder ownerToken) {
        try {
            stop(ownerToken);
        } catch (RuntimeException error) {
            Log.w(TAG, "recording owner died; cleanup failed", error);
        }
    }

    private void cleanupAfterFailure() {
        try {
            if (mAudioRecorder != null) {
                mAudioRecorder.close();
            }
        } catch (RuntimeException ignored) {
            // The original startup error is more useful.
        }
        try {
            if (mVideoProcess != null && mVideoProcess.isAlive()) mVideoProcess.destroyForcibly();
        } finally {
            reset();
        }
    }

    private void reset() {
        unlinkOwner();
        mVideoProcess = null;
        if (mLogicalVideo != null) {
            try { mLogicalVideo.close(); }
            catch (RuntimeException error) { Log.w(TAG, "Cannot release video recorder", error); }
            mLogicalVideo = null;
        }
        mAudioRecorder = null;
        mState = State.IDLE;
        deleteTemporaryFiles();
        mOutputPath = null;
        mVideoPath = null;
        mAudioPath = null;
        mMuxPath = null;
        mVideoLogPath = null;
        mVideoStartedNanos = 0L;
        mAudioStartedNanos = 0L;
        mAudioUsable = false;
        mAudioKind = "none";
    }

    private void unlinkOwner() {
        if (mOwnerToken != null && mOwnerDeath != null) {
            try {
                mOwnerToken.unlinkToDeath(mOwnerDeath, 0);
            } catch (RuntimeException error) {
                Log.w(TAG, "cannot unlink recording owner", error);
            }
        }
        mOwnerToken = null;
        mOwnerDeath = null;
    }

    private void deleteTemporaryFiles() {
        deleteIfPresent(mVideoPath);
        deleteIfPresent(mAudioPath);
        deleteIfPresent(mMuxPath);
        deleteIfPresent(mVideoLogPath);
    }

    private static void deleteIfPresent(final String path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(new File(path).toPath());
        } catch (IOException error) {
            Log.w(TAG, "cannot remove temporary recording file " + path, error);
        }
    }

    private String readVideoLog() {
        if (mVideoLogPath == null) {
            return "no screenrecord log";
        }
        try (InputStream input = Files.newInputStream(new File(mVideoLogPath).toPath())) {
            return new String(ByteStreams.readUpTo(input, 2_048), StandardCharsets.UTF_8).trim();
        } catch (IOException error) {
            return usefulMessage(error);
        }
    }


    private long awaitVideoOutput() throws IOException {
        final File output = new File(mVideoPath);
        final long started = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.RECORDING_STARTUP,
                VIDEO_START_TIMEOUT_MILLIS, 10L,
                () -> {
                    if (output.length() > 0L) {
                        return SystemClock.elapsedRealtimeNanos();
                    }
                    checkVideoStartup();
                    return 0L;
                }, value -> value > 0L);
        if (started > 0L) {
            return started;
        }
        throw new IOException("screenrecord produced no video during startup");
    }

    private void checkVideoStartup() throws IOException {
        if (mVideoProcess != null && !mVideoProcess.isAlive()) {
            throw new IOException("screenrecord stopped during startup: " + readVideoLog());
        }
    }


    private static void validateVideoOptions(
            final int width,
            final int height,
            final int bitrateMbps) {
        final boolean nativeSize = width == 0 && height == 0;
        final boolean validScaledSize = width >= 2
                && height >= 2
                && width <= MAX_CAPTURE_DIMENSION
                && height <= MAX_CAPTURE_DIMENSION
                && (width & 1) == 0
                && (height & 1) == 0;
        if (!nativeSize && !validScaledSize) {
            throw new IllegalArgumentException("invalid recording size");
        }
        if (bitrateMbps < MIN_BITRATE_MBPS
                || bitrateMbps > MAX_BITRATE_MBPS) {
            throw new IllegalArgumentException("invalid recording bitrate");
        }
    }

    private static String usefulMessage(final Throwable error) {
        final String message = error.getMessage();
        return message == null || message.isEmpty()
                ? error.getClass().getSimpleName() : message;
    }
}
