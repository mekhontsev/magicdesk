package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.ParcelFileDescriptor;
import android.view.Display;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** On-demand capture. Callers own selection and publication, not a second capture backend. */
final class CaptureService {
    private static final int MAX_CAPTURE_BYTES = 32 * 1024 * 1024;
    private final Context mContext;

    CaptureService(final Context context) { mContext = context.getApplicationContext(); }

    Image capture(final CaptureRequest request) throws IOException {
        if (request == null) throw new IllegalArgumentException("capture request is required");
        if (request.target() == CaptureRequest.Target.TASK) return captureTask(request);
        final var output = new ByteArrayOutputStream();
        final Frame display = writeDisplay(request, output, MAX_CAPTURE_BYTES);
        return new Image(request, display.width(), display.height(), display.rotation(),
                request.regionFor(display.width(), display.height()), output.toByteArray(), null);
    }

    void writeDisplayPng(int displayId, OutputStream output) throws IOException {
        writeDisplay(new CaptureRequest(CaptureRequest.Target.DISPLAY, displayId, null),
                output, Long.MAX_VALUE);
    }

    private Frame writeDisplay(CaptureRequest request, OutputStream output, long limit) throws IOException {
        final Frame display = resolve(request.id());
        final CaptureRequest.Region region = request.regionFor(display.width(), display.height());
        CaptureRequest.requireDisplayOutput(region.width(), region.height());
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(
                ShellAccess.openDisplayCapture(display.source(),
                        new Rect(region.left(), region.top(), region.right(), region.bottom()),
                        region.width(), region.height()))) {
            copyPng(input, output, limit);
        }
        // Reject an observed geometry change instead of returning stale coordinate metadata.
        display.requireSameGeometry(resolve(display.displayId()));
        return display;
    }

    private Image captureTask(final CaptureRequest request) throws IOException {
        final CaptureRequest.Region region = request.region();
        final Rect crop = region == null ? null
                : new Rect(region.left(), region.top(), region.right(), region.bottom());
        try (TaskCapture capture = ShellAccess.openTaskCapture(request.id(), crop, 0, 0);
             InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(capture.png)) {
            final TaskCapture.Info info = capture.info;
            if (info.taskId() != request.id()) throw new IOException("task capture identity mismatch");
            return new Image(request, info.width(), info.height(), info.rotation(),
                    request.regionFor(info.width(), info.height()), readBounded(input), info);
        }
    }

    Samples samplePixels(final int displayId, final int[] x, final int[] y) throws IOException {
        var bounds = CaptureRequest.pixelBounds(x, y);
        final Frame display = resolve(displayId);
        display.requirePixel(bounds.right() - 1, bounds.bottom() - 1);
        final int[] colors = ShellAccess.captureDisplayPixels(display.source(), x, y);
        display.requireSameGeometry(resolve(displayId));
        return new Samples(display, colors);
    }

    private Frame resolve(final int displayId) throws IOException {
        if (displayId < 0) throw new IllegalArgumentException("invalid display id");
        final DisplayManager manager = mContext.getSystemService(DisplayManager.class);
        final Display target = manager == null ? null : manager.getDisplay(displayId);
        if (target == null) throw new IOException("display is unavailable");
        // Application resources may currently describe an Activity on another
        // display. Bind metrics to the capture target, not that Activity.
        final Display display = mContext.createDisplayContext(target).getDisplay();
        final Point size = new Point();
        display.getRealSize(size);
        if (size.x <= 0 || size.y <= 0) throw new IOException("display has invalid dimensions");
        return new Frame(displayId, size.x, size.y, display.getRotation());
    }

    private static byte[] readBounded(final InputStream input) throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        copyPng(input, output, MAX_CAPTURE_BYTES);
        return output.toByteArray();
    }

    static void copyPng(InputStream input, OutputStream output, long limit) throws IOException {
        final byte[] buffer = new byte[32 * 1024];
        long bytes = 0;
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (read > limit - bytes) throw new IOException("capture is too large");
            bytes += read;
            output.write(buffer, 0, read);
        }
        if (bytes == 0) throw new IOException("capture returned no image");
    }

    record Frame(int displayId, int width, int height, int rotation) {
        DisplayCaptureSource source() { return DisplayCaptureSource.logical(displayId); }

        void requirePixel(final int x, final int y) {
            if (x < 0 || y < 0 || x >= width || y >= height) {
                throw new IllegalArgumentException("pixel coordinate is outside the display");
            }
        }

        void requireSameGeometry(final Frame current) throws IOException {
            if (!equals(current)) throw new IOException("display changed during capture; inspect its geometry again");
        }
    }

    record Image(CaptureRequest request, int sourceWidth, int sourceHeight, int rotation,
            CaptureRequest.Region region, byte[] png, TaskCapture.Info task) { }
    record Samples(Frame display, int[] colors) { }
}
