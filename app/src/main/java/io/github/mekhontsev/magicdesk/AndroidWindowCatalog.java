package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.system.ErrnoException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** The picker, direct requests and the optional desktop menu share one current-profile selection. */
final class AndroidWindowCatalog {
    private ApplicationCatalog source;
    private Consumer<List<AppItem>> ready;
    private final Runnable changed = this::deliver;

    void load(Context context, Consumer<List<AppItem>> callback) {
        ready = callback;
        source = ApplicationCatalog.get(context);
        source.ensureAndroid();
        source.subscribe(changed);
        deliver();
    }

    private void deliver() {
        if (source == null || source.snapshot().android().loading()) return;
        var apps = source.androidApps(false).stream()
                .filter(app -> app.launchTarget.activityClassName.isEmpty()
                        && AndroidWindowProtocol.validPackage(app.packageName)).toList();
        var callback = ready;
        cancel();
        callback.accept(apps);
    }

    void cancel() {
        if (source != null) source.unsubscribe(changed);
        source = null;
        ready = null;
    }

    static int[] windowIcon(AppItem app) {
        if (!(app.icon instanceof BitmapDrawable icon)) return null;
        int size = AndroidWindowProtocol.ICON_SIZE;
        Bitmap source = icon.getBitmap();
        try {
            Bitmap scaled = Bitmap.createScaledBitmap(source, size, size, true);
            try {
                int[] argb = new int[size * size];
                scaled.getPixels(argb, 0, size, 0, 0, size, size);
                return argb;
            } finally {
                if (scaled != source) scaled.recycle();
            }
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    // One writer per opted-in session. No image work or socket backpressure on a viewer or input thread.
    static void export(ParcelFileDescriptor owned, List<AppItem> apps, BooleanSupplier cancelled)
            throws IOException, ErrnoException {
        try (owned) {
            var sink = new StructPollfd();
            sink.fd = owned.getFileDescriptor();
            sink.events = (short)OsConstants.POLLOUT;
            var events = new StructPollfd[]{sink};
            final int maxEntry = 36 * 1024;
            var out = ByteBuffer.allocate(maxEntry * 2);
            int count = Math.min(apps.size(), 8192);
            out.putInt(count);
            for (int i = 0; i < count; i++) {
                if (cancelled.getAsBoolean()) return;
                if (out.remaining() < maxEntry) flush(out, events, cancelled);
                var app = apps.get(i);
                byte[] name = app.packageName.getBytes(StandardCharsets.US_ASCII);
                byte[] label = app.label.getBytes(StandardCharsets.UTF_8);
                field(out, name);
                field(out, label.length < 1024 ? label : name);
                byte[] image = null;
                if (app.icon instanceof BitmapDrawable drawable) {
                    try { image = LauncherExportIcon.encode(drawable.getBitmap(), AndroidWindowProtocol.ICON_SIZE, unused -> { }); }
                    catch (IOException | RuntimeException ignored) { /* Generic icon for this entry only. */ }
                }
                if (image == null || image.length > 32768) out.putInt(0);
                else field(out, image);
            }
            flush(out, events, cancelled);
        }
    }

    private static void flush(ByteBuffer out, StructPollfd[] events, BooleanSupplier cancelled)
            throws IOException, ErrnoException {
        out.flip();
        while (out.hasRemaining() && !cancelled.getAsBoolean()) {
            try {
                if (Os.write(events[0].fd, out) <= 0) throw new IOException("Menu stream closed");
            } catch (ErrnoException error) {
                // EVENT_WAIT: only on backpressure. A transferred socket can be
                // writable without allowing the recipient to change socket options.
                if (error.errno != OsConstants.EAGAIN || Os.poll(events, 5000) == 0) throw error;
            }
        }
        out.clear();
    }

    private static void field(ByteBuffer out, byte[] bytes) {
        out.putInt(bytes.length).put(bytes);
    }
}
