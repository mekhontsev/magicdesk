package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.RemoteException;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.media.MediaRecorder;
import android.view.Display;
import android.view.Surface;
import java.io.IOException;

/** Encoder and compositor lease for a logical source, owned by ShellDisplayRecordingSession. */
final class LogicalDisplayRecording implements AutoCloseable {
    private MediaRecorder recorder;
    private Surface surface;
    private Runnable detach;

    static Display requireDisplay(Context context, int id, String uniqueId) throws IOException {
        var display = context.getSystemService(DisplayManager.class).getDisplay(id);
        try {
            if (display == null || !uniqueId.equals(FrameworkRuntime.current().virtualDisplays()
                    .describe(display, false).uniqueId)) throw new IOException("Recording display changed");
            return display;
        } catch (ReflectiveOperationException error) {
            throw new IOException("Cannot identify recording display", error);
        }
    }

    @SuppressWarnings("deprecation")
    void start(Context context, Display display, String path, int width, int height, int mbps, IRecordingOutput owner) throws IOException {
        var size = new Point();
        display.getRealSize(size);
        if (width == 0) {
            width = size.x & ~1;
            height = size.y & ~1;
        }
        recorder = ShellMediaRecorder.create(context);
        recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
        recorder.setVideoSize(width, height);
        recorder.setVideoFrameRate(30);
        recorder.setVideoEncodingBitRate(mbps * 1_000_000);
        recorder.setOutputFile(path);
        recorder.prepare();
        surface = recorder.getSurface();
        recorder.start();
        try {
            detach = FrameworkRecordingOutput.attach(owner, display,
                    new Rect(0, 0, size.x, size.y), surface, width, height);
        } catch (ReflectiveOperationException | RemoteException error) {
            throw new IOException("Cannot attach recording surface", error);
        }
    }

    void stop() { recorder.stop(); }

    @Override public void close() {
        ResourceCleanup.run(() -> { if (detach != null) detach.run(); },
                () -> { if (surface != null) surface.release(); },
                () -> { if (recorder != null) recorder.release(); });
    }
}
