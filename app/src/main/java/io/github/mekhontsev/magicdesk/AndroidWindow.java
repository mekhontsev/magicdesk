package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.RemoteException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

/** An authorized Android task and its replaceable output into a Linux toplevel. */
final class AndroidWindow implements AutoCloseable {
    static final int PACKET_BYTES = 4 * Integer.BYTES;
    private static final int SIZE = 10;
    private final Handler handler;
    private final int socket;
    private final AndroidWindowTarget grant;
    private final Consumer<Throwable> end;
    private final Runnable ready;
    private final java.util.function.IntConsumer fullscreen;
    private final AndroidWindowContent contentChannel;
    private int immersive;
    private int output = -1, generation, observedTask = -1;
    private boolean focused, clientFocus, visible = true, started, suspended, closed;
    private ApplicationDisplay display;
    private AppPresentationProfileStore.Watch profileWatch;
    private AppPresentationProfile profile;
    private VirtualDisplaySpec requested, size;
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
        this.handler = handler;
        this.socket = socket;
        this.grant = grant;
        this.end = end;
        this.ready = ready;
        this.fullscreen = fullscreen;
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
            case SIZE -> configure(a, b, c);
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

    private void configure(int width, int height, int dpi) throws Exception {
        requested = new VirtualDisplaySpec(width, height, dpi);
        if ((long)width * height > 4_194_304) throw new IOException("Window exceeds the frame budget");
        if (profileWatch == null) {
            var app = grant.app().identity;
            profileWatch = AppPresentationProfileStore.watch(app, () -> handler.post(this::refreshProfile));
            profile = AppPresentationProfileStore.load(app);
        }
        applySize();
    }

    private void refreshProfile() {
        if (closed) return;
        try {
            profile = AppPresentationProfileStore.load(grant.app().identity);
            applySize();
        } catch (Exception | LinkageError error) { end.accept(error); }
    }

    private void applySize() throws Exception {
        // Keep the client's unscaled DPI even when two requests hit the same display limit.
        var next = profile == null ? requested
                : requested.withScaledDensity(profile.scaledDensityDpi(requested.densityDpi));
        if (display == null) {
            size = next;
            launch();
            return;
        }
        boolean pixelsChanged = size.width != next.width || size.height != next.height;
        if (!pixelsChanged && size.densityDpi == next.densityDpi) return;
        if (input != null) input.blur();
        display.resize(next);
        size = next;
        if (pixelsChanged && viewer != null) attach();
        publish();
    }

    private void launch() throws Exception {
        grant.revalidate();
        display = DisplayOperations.openWindow(size, grant, () -> handler.post(
                () -> end.accept(new IOException("Display service disconnected"))));
        display.prepareDrop(contentChannel.drag, handler, () -> {
            if (closed) return;
            try { startApp(); }
            catch (Exception | LinkageError error) { end.accept(error); }
        });
    }

    private void startApp() throws Exception {
        grant.revalidate();
        display.start(grant, new IWindowDisplayObserver.Stub() {
            @Override public void changed(int taskId, int userId, String name, int immersive) {
                handler.post(() -> observe(taskId, userId, name, immersive));
            }
            @Override public void failed(String reason) {
                handler.post(() -> end.accept(new IOException(reason)));
            }
            @Override public void suspended() {
                handler.post(AndroidWindow.this::suspend);
            }
        });
    }

    private void suspend() {
        if (closed || !started || suspended) return;
        suspended = true;
        try {
            detach();
            publish();
        } catch (RuntimeException | LinkageError error) { end.accept(error); }
    }

    private void observe(int taskId, int userId, String packageName, int mode) {
        if (closed) return;
        if (taskId < 0 || display.receiver(taskId)) {
            if (started) end.accept(null);
            return;
        }
        var item = grant.app();
        if (!item.profile.owns(userId) || !item.packageName.equals(packageName)
                || grant.task() != null && grant.task().taskId != taskId
                || started && observedTask != taskId) {
            end.accept(new IOException("The window no longer belongs to the selected application"));
            return;
        }
        if (mode >= 0 && mode != immersive) {
            immersive = mode;
            fullscreen.accept(mode);
        }
        if (closed || started && !suspended) return;
        suspended = false;
        if (!started) {
            observedTask = taskId;
            started = true;
            ready.run();
        }
        try { syncViewer(); }
        catch (Exception | LinkageError error) { end.accept(error); }
    }

    boolean hosts(TaskRepository.TaskEntry task) {
        return started && observedTask == task.taskId && display.contains(task.displayId)
                && grant.app().profile.owns(task.userId) && grant.app().packageName.equals(task.packageName);
    }

    private void syncViewer() throws IOException, RemoteException {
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

    @Override public void close() {
        closed = true;
        if (profileWatch != null) profileWatch.close();
        contentChannel.drag.close();
        link = null;
        try { detach(); }
        finally { if (display != null) display.close(); }
    }
}
