package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.MediaRecorder;

import java.io.IOException;

/** Records one framework MediaRecorder audio source from the shell service. */
public final class MediaRecorderAudioRecorder
        implements PlatformAudioCaptureDriver.Recorder {
    private static final int SAMPLE_RATE_HZ = 48_000;
    private static final int BIT_RATE = 96_000;

    private final Context mContext;
    private final String mOutputPath;
    private final int mAudioSource;
    private MediaRecorder mRecorder;
    private boolean mStarted;

    public MediaRecorderAudioRecorder(
            final Context context,
            final String outputPath,
            final int audioSource) {
        mContext = context;
        mOutputPath = outputPath;
        mAudioSource = audioSource;
    }

    @Override
    @SuppressLint({"MissingPermission", "WrongConstant"})
    public void start() throws IOException {
        if (mRecorder != null) {
            throw new IllegalStateException("audio recorder already started");
        }
        final MediaRecorder recorder = ShellMediaRecorder.create(mContext);
        try {
            recorder.setAudioSource(mAudioSource);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioChannels(1);
            recorder.setAudioSamplingRate(SAMPLE_RATE_HZ);
            recorder.setAudioEncodingBitRate(BIT_RATE);
            recorder.setOutputFile(mOutputPath);
            recorder.prepare();
            recorder.start();
            mRecorder = recorder;
            mStarted = true;
        } catch (IOException | RuntimeException error) {
            recorder.release();
            throw error;
        }
    }

    @Override
    public void stop() {
        final MediaRecorder recorder = mRecorder;
        if (recorder == null) {
            return;
        }
        mRecorder = null;
        try {
            if (mStarted) {
                recorder.stop();
            }
        } finally {
            mStarted = false;
            recorder.release();
        }
    }

    @Override
    public void close() {
        stop();
    }
}
