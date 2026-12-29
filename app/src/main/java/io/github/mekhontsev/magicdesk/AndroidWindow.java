package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.RemoteException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

/** An authorized Android task and its replaceable output into a Linux toplevel. */
final class AndroidWindow extends ApplicationWindow {
    static final int PACKET_BYTES = 4 * Integer.BYTES;
    private static final int SIZE = 10;
    private final int socket;
    private final AndroidWindowContent contentChannel;
    private int output = -1, generation;
    private boolean focused, clientFocus, visible = true;
    private IDisplayViewer viewer;
    private AndroidWindowFrames frames;
    private AndroidWindowInput input;
    record Link(int taskId, int displayId, String packageName, int outputDisplayId, boolean attached,
            boolean focused, int width, int height, int densityDpi, int reportedPid, long reportedWindow) { }
    private volatile Link link;
    private int reportedPid;
    private long reportedWindow;

    Link link() { return link; }

    private void publish() {
        if (started && !closed) link = new Link(observedTask, display.id(), grant.app().packageName, output,
                viewer != null, viewer != null && focused && clientFocus, size.width, size.height, size.densityDpi,
                reportedPid, reportedWindow);
    }

    AndroidWindow(Handler handler, int socket, AndroidWindowTarget grant,
            Consumer<Throwable> end, Runnable ready, java.util.function.IntConsumer fullscreen, AndroidWindowContent contentChannel) {
        super(handler, grant, end, ready, fullscreen);
        this.socket = socket;
        this.contentChannel = contentChannel;
    }

    void receive(ByteBuffer batch) throws Exception {
        batch.flip();
        while (batch.remaining() >= PACKET_BYTES) {
            int type = batch.getInt(), a = batch.getInt(), b = batch.getInt(), c = batch.getInt();
            // Only adjacent, complete sizes supersede one another. Input uses the
            // exact geometry in effect at its position in the stream.
            if (type == SIZE && batch.remaining() >= PACKET_BYTES && batch.getInt(batch.position()) == SIZE) continue;
            receive(type, a, b, c);
        }
        batch.compact();
    }

    void receive(int type, int a, int b, int c) throws Exception {
        switch (type) {
            case SIZE -> {
                if ((long) a * b > 4_194_304) throw new IOException("Window exceeds the frame budget");
                configure(new VirtualDisplaySpec(a, b, c));
            }
            case 11 -> { if (frames != null) frames.release(a, b); }
            case 12 -> {
                clientFocus = a == 1;
                if (!clientFocus) contentChannel.cancelPaste();
                if (!clientFocus) blurInput();
                publish();
            }
            case 13 -> {
                visible = a == 1;
                syncViewer();
            }
            case 14 -> { if (input != null && focused && clientFocus) input.key(a, b == 1); }
            case 15 -> {
                if (input != null && contentChannel.drag.permits(a, focused)) input.pointer(a, b, c);
            }
            case 16 -> { if (input != null && focused) input.scroll(a, b, c); }
            case 17, 18 -> {
                boolean paste = type == 18;
                boolean available = focused && viewer != null && c == generation && (!paste || clientFocus);
                contentChannel.request(a, b, available ? display : null, observedTask, paste);
            }
            case 19, 20 -> contentChannel.drag.response(a, type == 19);
            case 21 -> {
                // Client-local telemetry only. Never use these values for placement, input or admission.
                if (reportedPid != 0 || a <= 0 || b == 0) throw new IOException("Invalid window identity");
                reportedPid = a;
                reportedWindow = Integer.toUnsignedLong(b);
                publish();
            }
            default -> throw new IOException("Unknown Android window request");
        }
    }

    void clipboardChanged(AndroidContentPayload content) throws IOException {
        if (clientFocus && focused && viewer != null) contentChannel.clipboardChanged(content);
    }

    void output(int displayId, boolean focus) throws IOException, RemoteException {
        if (!focus) contentChannel.cancelPaste();
        if (output != displayId) detach();
        else if (focused && !focus) blurInput();
        if (focus) contentChannel.drag.focused();
        focused = focus;
        output = displayId;
        syncViewer();
    }

    private void blurInput() throws RemoteException {
        if (input == null) return;
        if (contentChannel.drag.holding()) input.releaseKeys();
        else input.blur();
    }

    @Override void beforeResize() throws RemoteException {
        if (input != null) input.blur();
    }

    @Override void resized(boolean pixelsChanged) throws IOException, RemoteException {
        if (pixelsChanged && viewer != null) attach();
        publish();
    }

    @Override void prepare() {
        display.prepareDrop(contentChannel.drag, handler, () -> {
            if (closed) return;
            try { startApp(); }
            catch (Exception | LinkageError error) { end.accept(error); }
        });
    }

    @Override void syncViewer() throws IOException, RemoteException {
        if (!started || suspended || !visible || output < 0) detach();
        else if (viewer == null) {
            viewer = display.viewer(DesktopDisplayCatalog.require(output, null));
            attach();
        }
        publish();
    }

    private void attach() throws IOException, RemoteException {
        var next = new AndroidWindowFrames(handler, socket, ++generation, size, end);
        try { viewer.attach(next.surface(), null); }
        catch (RemoteException | RuntimeException | Error failure) {
            next.close();
            throw failure;
        }
        if (frames != null) frames.close();
        frames = next;
        input = new AndroidWindowInput(viewer, size);
        contentChannel.drag.bind(input);
    }

    private void detach() {
        contentChannel.cancel();
        contentChannel.drag.bind(null);
        input = null;
        try { if (viewer != null) viewer.close(); }
        catch (RemoteException error) { throw new IllegalStateException("Viewer disconnected", error); }
        finally {
            viewer = null;
            if (frames != null) { frames.close(); frames = null; }
        }
    }

    @Override void releaseOutput() {
        contentChannel.drag.close();
        link = null;
        detach();
    }
}
