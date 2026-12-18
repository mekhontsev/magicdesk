package io.github.mekhontsev.magicdesk;

import android.content.Context;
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
    static final int MAX_CAPTURE_BYTES = 32 * 1024 * 1024;
    private final Context mContext;

    CaptureService(final Context context) { mContext = context.getApplicationContext(); }

    Image capture(final CaptureRequest request, CaptureRequest.Output options) throws IOException {
        if (request == null) throw new IllegalArgumentException("capture request is required");
        if (request.target() == CaptureRequest.Target.TASK) return captureTask(request, options);
        final var output = new ByteArrayOutputStream();
        final Frame display = resolve(request.id());
        final var region = request.regionFor(display.width(), display.height());
        final String digest = writeDisplay(display, region, output, options);
        return new Image(request, display.width(), display.height(), display.rotation(),
                region, output.size() == 0 ? null : output.toByteArray(), null, digest);
    }

    void writeDisplayPng(int displayId, OutputStream output) throws IOException {
        var display = resolve(displayId);
        writeDisplay(display, new CaptureRequest.Region(0, 0, display.width(), display.height()), output, null);
    }

    private String writeDisplay(Frame display, CaptureRequest.Region region, OutputStream output,
            CaptureRequest.Output options) throws IOException {
        int[] size = CaptureScaling.fittedSize(region.width(), region.height(),
                options == null ? 0 : options.maxWidth(), options == null ? 0 : options.maxHeight());
        CaptureRequest.requireDisplayOutput(size[0], size[1]);
        String digest;
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(
                ShellAccess.openDisplayCapture(display.source(),
                        new Rect(region.left(), region.top(), region.right(), region.bottom()),
                        size[0], size[1], options == null ? null : options.baseline(), options != null && options.metadataOnly()))) {
            digest = readFrame(input, output, options);
        }
        // Reject an observed geometry change instead of returning stale coordinate metadata.
        display.requireSameGeometry(resolve(display.displayId()));
        return digest;
    }

    private Image captureTask(final CaptureRequest request, CaptureRequest.Output options) throws IOException {
        final CaptureRequest.Region region = request.region();
        final Rect crop = region == null ? null
                : new Rect(region.left(), region.top(), region.right(), region.bottom());
        try (TaskCapture capture = ShellAccess.openTaskCapture(request.id(), crop, options.maxWidth(), options.maxHeight(),
                    options.baseline(), options.metadataOnly());
             InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(capture.png)) {
            final TaskCapture.Info info = capture.info;
            if (info.taskId() != request.id()) throw new IOException("task capture identity mismatch");
            var output = new ByteArrayOutputStream();
            String digest = readFrame(input, output, options);
            return new Image(request, info.width(), info.height(), info.rotation(),
                    request.regionFor(info.width(), info.height()), output.size() == 0 ? null : output.toByteArray(), info, digest);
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
        // Even a display context can inherit the last Activity's maximum
        // bounds. Use the same logical pixels as the display catalog.
        final var size = DesktopDisplayCatalog.require(displayId, null);
        if (size.width <= 0 || size.height <= 0) throw new IOException("display has invalid dimensions");
        return new Frame(displayId, size.width, size.height, target.getRotation());
    }

    private static String readFrame(InputStream input, OutputStream output, CaptureRequest.Output options) throws IOException {
        if (options == null) {
            copyPng(input, output, Long.MAX_VALUE);
            return null;
        }
        byte[] digest = new byte[CaptureFingerprint.BYTES];
        new java.io.DataInputStream(input).readFully(digest);
        String hash = Hex.encode(digest);
        if (options.needsImage(hash)) copyPng(input, output, MAX_CAPTURE_BYTES);
        else if (input.read() != -1) throw new IOException("Unexpected frame payload");
        return hash;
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
            CaptureRequest.Region region, byte[] png, TaskCapture.Info task, String digest) { }
    record Samples(Frame display, int[] colors) { }
}
