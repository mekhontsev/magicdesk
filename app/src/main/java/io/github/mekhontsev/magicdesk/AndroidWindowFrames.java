package io.github.mekhontsev.magicdesk;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

/** One ImageReader generation, confined to its connection looper. */
final class AndroidWindowFrames implements AutoCloseable {
    static { System.loadLibrary("magicdesk_window_frames"); }
    private static native ByteBuffer allocate(int socket, int generation, int width, int height) throws IOException;
    private static native void discard(ByteBuffer pool);
    private static native void present(int socket, ByteBuffer pool, int generation, int slot,
            ByteBuffer rgba, int width, int height, int stride) throws IOException;
    static native int androidKey(int scan);
    static native void content(int socket, int fd, boolean clipboard) throws IOException;
    static native void exportDrag(int socket, int id, boolean offer, boolean text, int fd) throws IOException;

    private final int socket, generation;
    private final WindowFrameSlots slots;
    private final ImageReader reader;
    private final ByteBuffer pool;
    private final Consumer<Throwable> failed;
    private boolean closed, pending;

    AndroidWindowFrames(Handler handler, int socket, int generation, VirtualDisplaySpec size,
            Consumer<Throwable> failed) throws IOException {
        this.socket = socket;
        this.generation = generation;
        this.failed = failed;
        slots = new WindowFrameSlots(generation);
        reader = ImageReader.newInstance(size.width, size.height, PixelFormat.RGBA_8888, 3);
        try {
            reader.setOnImageAvailableListener(ignored -> drain(), handler);
            pool = allocate(socket, generation, size.width, size.height);
        } catch (IOException | RuntimeException | Error error) {
            reader.close();
            throw error;
        }
    }

    Surface surface() { return reader.getSurface(); }

    void release(int pool, int slot) {
        if (slots.release(pool, slot) && pending) drain();
    }

    private void drain() {
        if (closed) return;
        int slot = slots.take();
        pending = slot < 0;
        if (pending) return;
        try (Image image = reader.acquireLatestImage()) {
            if (image == null) { slots.release(generation, slot); return; }
            Image.Plane plane = image.getPlanes()[0];
            if (plane.getPixelStride() != 4 || image.getWidth() != reader.getWidth()
                    || image.getHeight() != reader.getHeight()) throw new IOException("Unexpected display format");
            present(socket, pool, generation, slot, plane.getBuffer(), image.getWidth(),
                    image.getHeight(), plane.getRowStride());
        } catch (IOException | RuntimeException error) { failed.accept(error); }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { reader.close(); }
        finally { discard(pool); }
    }
}
