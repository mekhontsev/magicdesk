package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import java.io.IOException;
import java.lang.reflect.Method;

/** Fresh task-surface capture, available independently of Desktop on API 34+. */
@SuppressLint({"BlockedPrivateApi", "PrivateApi"})
final class FrameworkTaskCaptureApi {
    record Frame(TaskCapture.Info info, Bitmap bitmap) { }

    Frame capture(final int taskId, final Rect crop) throws ReflectiveOperationException, IOException {
        if (taskId < 0) throw new IllegalArgumentException("invalid task id");
        final CaptureRequest.Region region = crop == null ? null
                : new CaptureRequest.Region(crop.left, crop.top, crop.right, crop.bottom);
        EventDrivenWaits.noteFrameworkWait(EventDrivenWaits.Reason.TASK_CAPTURE);
        final Object snapshot = HiddenTaskApi.takeTaskSnapshot(taskId);
        if (snapshot == null) throw new IOException("task " + taskId
                + " has no fresh capture; it may be hidden, unavailable or protected");
        return read(snapshot, taskId, region);
    }

    /**
     * Scales a capture down to fit maxWidth x maxHeight, keeping its aspect ratio; 0 leaves that
     * edge unbounded. Returns the source when it already fits; otherwise recycles the source.
     */
    static Bitmap fit(final Bitmap source, final int maxWidth, final int maxHeight) {
        final int[] target = fittedSize(source.getWidth(), source.getHeight(), maxWidth, maxHeight);
        Bitmap current = source;
        try {
            // A single bilinear step from a large frame samples too few pixels; halve first.
            while (current.getWidth() / 2 >= target[0] && current.getHeight() / 2 >= target[1]) {
                current = replace(current, source, Bitmap.createScaledBitmap(
                        current, current.getWidth() / 2, current.getHeight() / 2, true));
            }
            if (current.getWidth() != target[0] || current.getHeight() != target[1]) {
                current = replace(current, source,
                        Bitmap.createScaledBitmap(current, target[0], target[1], true));
            }
        } catch (RuntimeException | OutOfMemoryError error) {
            if (current != source) current.recycle();
            throw error;
        }
        if (current != source) source.recycle();
        return current;
    }

    private static Bitmap replace(final Bitmap current, final Bitmap source, final Bitmap next) {
        if (current != source && current != next) current.recycle();
        return next;
    }

    /** The largest size within the bounds with the source aspect ratio, never larger than it. */
    static int[] fittedSize(final int width, final int height, final int maxWidth, final int maxHeight) {
        if (width < 1 || height < 1 || maxWidth < 0 || maxHeight < 0) {
            throw new IllegalArgumentException("invalid capture size");
        }
        double scale = 1.0;
        if (maxWidth > 0) scale = Math.min(scale, (double) maxWidth / width);
        if (maxHeight > 0) scale = Math.min(scale, (double) maxHeight / height);
        return new int[] {
                Math.max(1, (int) Math.round(width * scale)),
                Math.max(1, (int) Math.round(height * scale))};
    }

    private Frame read(final Object snapshot, final int taskId, final CaptureRequest.Region region)
            throws ReflectiveOperationException, IOException {
        final Class<?> type = snapshot.getClass();
        Bitmap hardwareBitmap = null;
        Bitmap softwareBitmap = null;
        try (SnapshotImage image = new SnapshotImage(snapshot)) {
            if (!image.valid() || !(Boolean) type.getMethod("isRealSnapshot").invoke(snapshot)) {
                throw new IOException("task capture returned no real image");
            }
            final int width = image.width(), height = image.height();
            if (width < 1 || height < 1 || width > 8192 || height > 8192) {
                throw new IOException("task capture dimensions exceed supported bounds");
            }
            final Point size = (Point) type.getMethod("getTaskSize").invoke(snapshot);
            if (size == null || size.x < 1 || size.y < 1) throw new IOException("invalid task capture size");
            final CaptureRequest.Region selected = new CaptureRequest(CaptureRequest.Target.TASK,
                    taskId, region).regionFor(width, height);
            hardwareBitmap = image.bitmap();
            if (hardwareBitmap == null) throw new IOException("task capture returned no readable bitmap");
            softwareBitmap = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false);
            if (softwareBitmap == null) throw new IOException("task capture could not be read");
            final int rotation = (Integer) type.getMethod("getRotation").invoke(snapshot);
            final ComponentName activity = (ComponentName) type.getMethod("getTopActivityComponent").invoke(snapshot);
            final TaskCapture.Info info = new TaskCapture.Info(taskId, width, height, size.x, size.y,
                    rotation, activity == null ? "" : activity.flattenToShortString());
            final Bitmap result = Bitmap.createBitmap(softwareBitmap, selected.left(), selected.top(),
                    selected.width(), selected.height());
            if (result == softwareBitmap) softwareBitmap = null;
            return new Frame(info, result);
        } finally {
            if (hardwareBitmap != null) hardwareBitmap.recycle();
            if (softwareBitmap != null) softwareBitmap.recycle();
        }
    }

    /** Android 17 snapshots own their buffer; the retained raw getter returns null. */
    private static final class SnapshotImage implements AutoCloseable {
        private final Object snapshot;
        private final HardwareBuffer buffer;
        private final Method wrap, release;

        SnapshotImage(Object snapshot) throws ReflectiveOperationException {
            this.snapshot = snapshot;
            Method wrapping;
            try { wrapping = snapshot.getClass().getMethod("wrapToBitmap"); }
            catch (NoSuchMethodException absent) { wrapping = null; }
            wrap = wrapping;
            release = wrap == null ? null : snapshot.getClass().getMethod("closeBuffer");
            buffer = wrap == null ? (HardwareBuffer) snapshot.getClass()
                    .getMethod("getHardwareBuffer").invoke(snapshot) : null;
        }

        boolean valid() throws ReflectiveOperationException {
            return wrap == null ? buffer != null
                    : (Boolean) snapshot.getClass().getMethod("isBufferValid").invoke(snapshot);
        }

        int width() throws ReflectiveOperationException {
            return wrap == null ? buffer.getWidth()
                    : (Integer) snapshot.getClass().getMethod("getHardwareBufferWidth").invoke(snapshot);
        }

        int height() throws ReflectiveOperationException {
            return wrap == null ? buffer.getHeight()
                    : (Integer) snapshot.getClass().getMethod("getHardwareBufferHeight").invoke(snapshot);
        }

        Bitmap bitmap() throws ReflectiveOperationException {
            return wrap != null ? (Bitmap) wrap.invoke(snapshot) : Bitmap.wrapHardwareBuffer(buffer,
                    (ColorSpace) snapshot.getClass().getMethod("getColorSpace").invoke(snapshot));
        }

        @Override public void close() throws ReflectiveOperationException {
            if (release != null) release.invoke(snapshot);
            else if (buffer != null) buffer.close();
        }
    }
}
