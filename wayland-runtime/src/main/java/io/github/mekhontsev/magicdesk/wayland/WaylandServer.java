package io.github.mekhontsev.magicdesk.wayland;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import io.github.mekhontsev.magicdesk.hosted.HostedFrame;

import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.MessageQueue;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.system.Os;
import android.system.OsConstants;
import android.util.LongSparseArray;
import android.view.Display;
import io.github.mekhontsev.magicdesk.hosted.HostedProcessContext;
import io.github.mekhontsev.magicdesk.hosted.HostedServerLifecycle;
import io.github.mekhontsev.magicdesk.hosted.HostedFileExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.HashSet;
import java.util.function.LongConsumer;

public final class WaylandServer extends IWaylandServer.Stub {
    public static final String ACTION = "io.github.mekhontsev.magicdesk.wayland.SERVER_READY";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Context context;
    private final HostedServerLifecycle lifecycle;
    private final String hostPackage, session, token;
    private final LongSparseArray<Output> outputs = new LongSparseArray<>();
    private final LongSparseArray<Output> nativeOutputs = new LongSparseArray<>();
    private final ShellSurfaceCatalog shell = new ShellSurfaceCatalog();
    private final HashSet<Long> applicationViews = new HashSet<>();
    private final IBinder.DeathRecipient ownerDied = this::requestStop;
    private final Runnable deadline = this::expireAdmission;
    private IWaylandEvents owner;
    private long handle, lastOutput, lastClient, shellRevision;
    private DisplayManager displays;
    private int primaryRefresh;
    private DisplayTarget shellDisplay;
    private static final class DisplayTarget {
        int id = Display.DEFAULT_DISPLAY;
        int refresh;
    }
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { updateDisplay(id); }
        @Override public void onDisplayRemoved(int id) { updateDisplay(id); }
        @Override public void onDisplayChanged(int id) { updateDisplay(id); }
    };
    private long measuredFrames, dispatchNanos, renderNanos, maxDispatchNanos, maxRenderNanos;

    private void onFrameTiming(long dispatch, long render) {
        measuredFrames++;
        dispatchNanos += Math.max(0, dispatch);
        renderNanos += render;
        maxDispatchNanos = Math.max(maxDispatchNanos, dispatch);
        maxRenderNanos = Math.max(maxRenderNanos, render);
    }
    private ParcelFileDescriptor eventDescriptor;
    private final HostedFileExchange contentFiles;
    private final io.github.mekhontsev.magicdesk.hosted.HostedAppearanceBridge appearance =
            io.github.mekhontsev.magicdesk.hosted.HostedAppearanceBridge.fromEnvironment(new LinuxRequests());

    private static final class Output {
        final long id, window, handle;
        final DisplayTarget target;
        final FrameCredit credit = new FrameCredit();
        long generation;
        int width, height;
        Output(long id, long window, long handle, int width, int height, DisplayTarget target) {
            this.target = target;
            this.id = id; this.window = window; this.handle = handle; this.width = width; this.height = height;
        }
    }

    private WaylandServer() throws Exception {
        hostPackage = required("MAGICDESK_WAYLAND_PACKAGE");
        session = required("MAGICDESK_WAYLAND_SESSION");
        token = required("MAGICDESK_WAYLAND_TOKEN");
        context = HostedProcessContext.create(required("MAGICDESK_WAYLAND_EXECUTOR"));
        lifecycle = new HostedServerLifecycle(context.getPackageManager().getPackageUid(hostPackage, 0));
        var directory = Os.lstat(required("XDG_RUNTIME_DIR"));
        if (!OsConstants.S_ISDIR(directory.st_mode) || directory.st_uid != Process.myUid()
                || (directory.st_mode & 0777) != 0700)
            throw new SecurityException("Wayland runtime directory must be private to the executor");
        System.load(required("MAGICDESK_WAYLAND_LIBRARY"));
        contentFiles = new HostedFileExchange(required("XDG_RUNTIME_DIR") + "/content",
                System.getenv("MAGICDESK_WAYLAND_GUEST_CONTENT"),
                System.getenv("MAGICDESK_GUEST_FILES_SOCKET"), System.getenv("MAGICDESK_GUEST_FILES_TOKEN"));
    }

    public static void main(String[] arguments) throws Exception {
        Looper.prepareMainLooper();
        WaylandServer server = new WaylandServer();
        server.handler.postDelayed(server.deadline, 60_000);
        server.announce("attach", null);
        Looper.loop();
    }

    private void expireAdmission() { if (!lifecycle.retained()) System.exit(1); }

    @Override public synchronized void retain(IWaylandEvents next) throws RemoteException {
        lifecycle.checkCaller(Binder.getCallingUid());
        Objects.requireNonNull(next);
        if (owner != null) {
            if (!owner.asBinder().equals(next.asBinder())) throw new SecurityException("Wayland server already owned");
            return;
        }
        next.asBinder().linkToDeath(ownerDied, 0);
        owner = next;
        lifecycle.retain();
        handler.removeCallbacks(deadline);
        handler.post(this::start);
    }

    private void start() {
        if (!lifecycle.beginStart()) return;
        try {
            handle = nativeStart(Integer.parseInt(required("MAGICDESK_WAYLAND_WIDTH")),
                    Integer.parseInt(required("MAGICDESK_WAYLAND_HEIGHT")),
                    Double.parseDouble(required("MAGICDESK_WAYLAND_SCALE")),
                    io.github.mekhontsev.magicdesk.hosted.HostedRenderer.fromId(
                            required(io.github.mekhontsev.magicdesk.hosted.HostedRenderer.ENVIRONMENT)).softwareOnly());
            if (handle == 0) throw new IllegalStateException("Cannot start Wayland compositor");
            try {
                displays = context.getSystemService(DisplayManager.class);
                if (displays != null) displays.registerDisplayListener(displayListener, handler);
                updateDisplay(Display.DEFAULT_DISPLAY);
            } catch (RuntimeException error) {
                if (displays != null) displays.unregisterDisplayListener(displayListener);
                displays = null;
                updateDisplay(Display.DEFAULT_DISPLAY);
                android.util.Log.w("MagicDeskWayland", "Using independent frame clock", error);
            }
            if ("1".equals(System.getenv("MAGICDESK_WAYLAND_GUEST_SOCKET"))) exportGuestSocket();
            eventDescriptor = ParcelFileDescriptor.fromFd(nativeEventFd(handle));
            Looper.myQueue().addOnFileDescriptorEventListener(eventDescriptor.getFileDescriptor(),
                    MessageQueue.OnFileDescriptorEventListener.EVENT_INPUT, (descriptor, events) -> {
                        if ((events & MessageQueue.OnFileDescriptorEventListener.EVENT_ERROR) != 0) {
                            onError("Wayland event loop failed");
                            return 0;
                        }
                        return dispatch("Wayland event loop failed") ? MessageQueue.OnFileDescriptorEventListener.EVENT_INPUT : 0;
                    });
            if (lifecycle.ready()) announce("ready", nativeSocket(handle));
            else shutdown();
        } catch (IOException | RuntimeException error) {
            onError(error.getMessage());
            shutdown();
        }
    }

    private int refreshRate(int id) {
        Display display = displays == null ? null : displays.getDisplay(id);
        if (display == null || id == Display.DEFAULT_DISPLAY && display.getState() != Display.STATE_ON) return 0;
        int rate = Math.round(display.getRefreshRate() * 1000);
        return rate >= 1000 && rate <= 1_000_000 ? rate : 0;
    }

    // The executor Looper receives VSYNC from the primary display only. Other
    // displays can borrow that cadence, not its phase or its power state.
    private void updateDisplay(int id) {
        if (handle == 0) return;
        if (id == Display.DEFAULT_DISPLAY) {
            int rate = refreshRate(id);
            if (primaryRefresh == rate) return;
            primaryRefresh = rate;
            if (!nativeFrameClock(handle, rate)) onError("Cannot update Wayland frame clock");
        } else {
            int rate = -1;
            boolean changed = false;
            if (shellDisplay != null && shellDisplay.id == id) {
                rate = refreshRate(id);
                changed = applyRefresh(shellDisplay, rate);
            }
            for (int i = 0; i < outputs.size(); ++i) {
                DisplayTarget target = outputs.valueAt(i).target;
                if (target.id != id) continue;
                if (rate < 0) rate = refreshRate(id);
                changed |= applyRefresh(target, rate);
            }
            if (!changed) return;
        }
        dispatch("Wayland display update failed");
    }

    private boolean applyRefresh(DisplayTarget target, int refresh) {
        if (target.refresh == refresh) return false;
        target.refresh = refresh;
        if (target == shellDisplay && !nativeShellRefresh(handle, refresh))
            onError("Cannot update Wayland workspace refresh rate");
        for (int i = 0; i < outputs.size(); ++i) {
            Output output = outputs.valueAt(i);
            if (output.target == target && !nativeRefresh(output.handle, refresh))
                failed(output.id, "Cannot update Wayland output refresh rate");
        }
        return true;
    }

    @Override public void setDisplay(long id, boolean workspace, int displayId) {
        command(() -> {
            Output output = workspace ? null : outputs.get(id);
            DisplayTarget target = workspace ? (shell.owner() == id ? shellDisplay : null)
                    : output == null ? null : output.target;
            if (target == null || target.id == displayId) return;
            target.id = displayId;
            applyRefresh(target, displayId == Display.DEFAULT_DISPLAY ? 0 : refreshRate(displayId));
        });
    }

    private void exportGuestSocket() throws IOException {
        try {
            java.io.File directory = new java.io.File(required("XDG_RUNTIME_DIR"));
            var parent = Os.lstat(directory.getParent());
            String socket = new java.io.File(directory, nativeSocket(handle)).getPath();
            var endpoint = Os.lstat(socket);
            if (!OsConstants.S_ISDIR(parent.st_mode) || parent.st_uid != Process.myUid()
                    || (parent.st_mode & 0777) != 0700 || !OsConstants.S_ISSOCK(endpoint.st_mode)
                    || endpoint.st_uid != Process.myUid())
                throw new SecurityException("Guest socket needs a private executor-owned parent");
            // The authorized root executor may bind this session into a guest namespace.
            // The private parent stays inaccessible to other Android application UIDs.
            Os.chmod(directory.getPath(), 0755);
        } catch (android.system.ErrnoException error) {
            throw new IOException("Cannot expose the selected Wayland socket to its guest", error);
        }
    }

    private boolean dispatch(String failure) {
        if (nativeDispatch(handle) >= 0) return true;
        onError(failure);
        return false;
    }

    private void command(Runnable action) {
        lifecycle.checkReady(Binder.getCallingUid());
        handler.post(() -> {
            if (handle == 0) return;
            action.run();
            dispatch("Wayland command dispatch failed");
        });
    }

    private void output(long id, LongConsumer action) {
        command(() -> {
            Output output = outputs.get(id);
            if (output != null) action.accept(output.handle);
        });
    }

    private static native long[] nativeInspect(long handle, long window, int limit);
    @Override public void inspectWindow(long request, long window, int limit) {
        if (request <= 0 || window <= 0 || limit < 1 || limit > 256) throw new IllegalArgumentException("Invalid inspection");
        command(() -> {
            try { owner.inspection(request, nativeInspect(handle, window, limit)); }
            catch (RemoteException error) { requestStop(); }
        });
    }

    private boolean dimensions(long id, int width, int height) {
        if (width < 1 || height < 1 || width > 4096 || height > 4096) return false;
        long pixels = (long)width * height;
        for (int index = 0; index < outputs.size(); ++index) {
            Output output = outputs.valueAt(index);
            if (output.id != id) pixels += (long)output.width * output.height;
        }
        return pixels <= 16_777_216;
    }

    @Override public void openOutput(long id, long window, long shellOwner, long parentOutput, int width, int height, double scale) {
        command(() -> {
            boolean admitted = shellOwner == 0 ? !shell.contains(window)
                    : shellOwner == shell.owner() && shell.contains(window);
            if (!admitted || id <= lastOutput || outputs.size() >= 16 || !dimensions(id, width, height)
                    || ((shellOwner != 0 || parentOutput != 0) && scale != 1)) {
                failed(id, "Invalid or exhausted Wayland output lease");
                return;
            }
            lastOutput = id;
            Output parent = parentOutput == 0 ? null : outputs.get(parentOutput);
            if (parentOutput != 0 && (shellOwner != 0 || parent == null || parent.window != window)) {
                failed(id, "Invalid dependent output owner"); return;
            }
            long pointer = parent == null ? nativeOpenOutput(handle, window, width, height, scale)
                    : nativeBorrowDependents(parent.handle);
            if (pointer == 0) { failed(id, "Cannot open Wayland window output"); return; }
            if (!nativeSetVisible(pointer, false)) {
                nativeReleaseOutput(pointer);
                failed(id, "Cannot suspend Wayland output");
                return;
            }
            DisplayTarget target = parent != null ? parent.target : shellOwner != 0 ? shellDisplay : new DisplayTarget();
            if (target.refresh != 0 && !nativeRefresh(pointer, target.refresh)) {
                nativeReleaseOutput(pointer);
                failed(id, "Cannot set Wayland output refresh rate");
                return;
            }
            Output output = new Output(id, window, pointer, width, height, target);
            outputs.put(id, output);
            nativeOutputs.put(pointer, output);
        });
    }

    @Override public void viewport(long id, long generation, int x, int y, int width, int height, boolean configureClient,
            double scale) {
        command(() -> {
            Output output = outputs.get(id);
            if (output == null) { failed(id, generation, "Wayland output is unavailable"); return; }
            if (generation <= output.generation) return;
            if (x < -16384 || y < -16384 || x > 16384 || y > 16384
                    || (configureClient && (x != 0 || y != 0)) || !dimensions(id, width, height)
                    || !(configureClient ? nativeResize(output.handle, width, height, scale)
                        : nativeViewport(output.handle, x, y, width, height))) {
                failed(id, generation, "Cannot configure Wayland output viewport");
                return;
            }
            output.generation = generation;
            output.width = width; output.height = height;
        });
    }

    @Override public void releaseOutput(long id) {
        command(() -> {
            Output output = outputs.get(id);
            if (output == null) return;
            outputs.remove(id);
            nativeOutputs.remove(output.handle);
            nativeReleaseOutput(output.handle);
        });
    }
    @Override public void focus(long id, boolean focused) { output(id, pointer -> nativeFocus(pointer, focused)); }
    @Override public void scale(long id, double scale) {
        output(id, pointer -> { if (!nativeScale(pointer, scale)) failed(id, "Invalid Wayland output scale"); });
    }
    @Override public void setVisible(long id, boolean visible) {
        output(id, pointer -> {
            if (!nativeSetVisible(pointer, visible)) failed(id, "Cannot change Wayland output visibility");
        });
    }
    @Override public void pointer(long id, double x, double y) { output(id, pointer -> nativePointer(pointer, x, y)); }
    @Override public void touch(long id, int contact, int phase, double x, double y) {
        output(id, pointer -> nativeTouch(pointer, contact, phase, x, y));
    }
    @Override public void touchFrame(long id) { output(id, WaylandServer::nativeTouchFrame); }
    @Override public void cancelTouch(long id) { output(id, WaylandServer::nativeCancelTouch); }
    @Override public void pointerCapture(long id, long serial, boolean captured) {
        output(id, pointer -> nativePointerCapture(pointer, serial, captured));
    }
    @Override public void relative(long id, long serial, double dx, double dy) {
        output(id, pointer -> nativeRelative(pointer, serial, dx, dy));
    }
    @Override public void button(long id, double x, double y, int button, boolean down) {
        output(id, pointer -> nativeButton(pointer, x, y, button, down));
    }
    @Override public void scroll(long id, double x, double y, double horizontal, double vertical) {
        output(id, pointer -> nativeScroll(pointer, x, y, horizontal, vertical));
    }
    @Override public void key(long id, int androidKey, int scanCode, boolean down) {
        output(id, pointer -> nativeKey(pointer, androidKey, scanCode, down));
    }
    @Override public void closeWindow(long window, boolean force) { command(() -> nativeCloseWindow(handle, window, force)); }
    @Override public void text(long id, long editor, byte[] utf8, boolean composing, int cursor) {
        if (utf8 == null || utf8.length > WaylandText.MAX_BYTES || cursor < 0 || cursor > utf8.length)
            throw new IllegalArgumentException("Invalid Wayland text edit");
        output(id, pointer -> nativeText(pointer, editor, utf8, composing, cursor));
    }
    @Override public void editText(long id, long editor, long revision, int before, int after, byte[] text, boolean composing, int cursor) {
        if (before < 0 || after < 0 || before > WaylandText.MAX_BYTES || after > WaylandText.MAX_BYTES
                || text == null || text.length > WaylandText.MAX_BYTES || cursor < 0 || cursor > text.length)
            throw new IllegalArgumentException("Invalid Wayland text replacement");
        output(id, pointer -> nativeEditText(pointer, editor, revision, before, after, text, composing, cursor));
    }
    @Override public void confirmFullscreen(long window, long serial, boolean fullscreen) {
        command(() -> nativeConfirmFullscreen(handle, window, serial, fullscreen));
    }
    @Override public void confirmMaximized(long window, long serial, boolean maximized) {
        command(() -> nativeConfirmMaximized(handle, window, serial, maximized));
    }
    @Override public void confirmMinimize(long window, long serial) {
        command(() -> nativeConfirmMinimize(handle, window, serial));
    }

    @Override public void contentActive(boolean active) { command(() -> nativeContentEnable(handle, active)); }
    @Override public void drag(long id, int action, long offer, double x, double y, boolean accepted) {
        if (action < 0 || action > 6 || !Double.isFinite(x) || !Double.isFinite(y))
            throw new IllegalArgumentException("Invalid drag event");
        output(id, pointer -> nativeDrag(handle, pointer, action, offer, x, y, accepted));
    }
    @Override public void publishContent(int channel, long id, String types) {
        if (types == null || types.length() >= 8192) throw new IllegalArgumentException("Invalid content formats");
        command(() -> nativeContentPublish(handle, channel, id, types));
    }
    @Override public void readContent(int channel, long id, long request, String type) {
        if (type == null || type.length() >= 128) throw new IllegalArgumentException("Invalid content type");
        command(() -> nativeContentRead(handle, channel, id, request, type));
    }
    @Override public void replyContent(long request, ParcelFileDescriptor data) {
        try { lifecycle.checkReady(Binder.getCallingUid()); }
        catch (RuntimeException error) { closeDescriptor(data); throw error; }
        if (!handler.post(() -> {
            try { if (handle != 0) nativeContentReply(handle, request, data == null ? -1 : data.getFd()); }
            finally { closeDescriptor(data); }
        })) closeDescriptor(data);
    }
    @Override public ParcelFileDescriptor openContentFile(String uri) {
        lifecycle.checkReady(Binder.getCallingUid());
        try { return contentFiles.open(uri); }
        catch (IOException e) { throw new IllegalStateException("Cannot open guest file", e); }
    }
    @Override public void acceptAppearance(ParcelFileDescriptor socket) {
        try { lifecycle.checkReady(Binder.getCallingUid()); }
        catch (RuntimeException error) {
            io.github.mekhontsev.magicdesk.hosted.HostedSocketAdmission.discard(socket);
            throw error;
        }
        if (appearance == null) io.github.mekhontsev.magicdesk.hosted.HostedSocketAdmission.discard(socket);
        else appearance.offer(socket);
    }

    @Override public void acceptGuestFiles(ParcelFileDescriptor socket) {
        try { lifecycle.checkReady(Binder.getCallingUid()); contentFiles.acceptGuest(socket); }
        catch (RuntimeException error) { closeDescriptor(socket); throw error; }
    }
    @Override public String importContentFile(ParcelFileDescriptor file, String name) {
        try (file) {
            lifecycle.checkReady(Binder.getCallingUid());
            return contentFiles.importFile(file, name);
        } catch (IOException e) { throw new IllegalStateException("Cannot import guest file", e); }
    }
    private static void closeDescriptor(ParcelFileDescriptor fd) {
        if (fd != null) try { fd.close(); } catch (IOException ignored) { }
    }
    private void onContentOffer(int channel, long id, long pointer, String types) {
        Output output = nativeOutputs.get(pointer);
        try { owner.contentOffer(channel, id, output == null ? 0 : output.id, types); }
        catch (RemoteException error) { requestStop(); }
    }
    private void onContentRequest(int channel, long id, long request, String type) {
        try { owner.contentRequest(channel, id, request, type); }
        catch (RemoteException error) { requestStop(); }
    }
    private void onContentReply(long request, int fd) {
        try (ParcelFileDescriptor data = fd < 0 ? null : ParcelFileDescriptor.adoptFd(fd)) {
            owner.contentReply(request, data);
        } catch (IOException | RemoteException error) { requestStop(); }
    }
    private void onDragEvent(long pointer, long offer, boolean finished, boolean accepted) {
        Output output = nativeOutputs.get(pointer);
        if (output == null) return;
        try { owner.dragEvent(output.id, offer, finished, accepted); }
        catch (RemoteException error) { requestStop(); }
    }

    @Override public void setShellOutput(long id, int width, int height) {
        command(() -> {
            if (id <= 0 || width < 1 || height < 1 || width > 16384 || height > 16384) {
                shellOutput(id, 0, 0, "Invalid Wayland shell output dimensions");
                return;
            }
            if (shell.owner() != id && !shell.acquire(id)) {
                shellOutput(id, 0, 0, "Wayland shell output already owned or lease expired");
                return;
            }
            if (!nativeShellOutput(handle, width, height)) {
                releaseShellOutput(id);
                shellOutput(id, 0, 0, "Cannot configure Wayland shell output");
                return;
            }
            if (shellDisplay == null) shellDisplay = new DisplayTarget();
            shellOutput(id, width, height, "");
        });
    }

    @Override public void releaseShell(long id) { command(() -> releaseShellOutput(id)); }

    @Override public void publishToplevel(long binding, long id, String title, String appId,
            boolean active, boolean maximized, boolean fullscreen, boolean minimized, boolean removed) {
        command(() -> {
            if (binding <= 0 || shell.owner() != binding) return;
            if (title == null || appId == null || !nativeToplevel(handle, id,
                    title.getBytes(StandardCharsets.UTF_8), appId.getBytes(StandardCharsets.UTF_8),
                    active, maximized, fullscreen, minimized, removed)) {
                releaseShellOutput(binding);
                shellOutput(binding, 0, 0, "Invalid workspace toplevel publication");
            }
        });
    }

    private void onToplevelAction(long id, int action) {
        if (shell.owner() <= 0) return;
        try { owner.toplevelAction(shell.owner(), id, action); }
        catch (RemoteException error) { requestStop(); }
    }

    private void releaseShellOutput(long id) {
        if (id == 0 || shell.owner() != id) return;
        // Native destruction publishes removals under the old owner before it is revoked.
        nativeShellOutput(handle, 0, 0);
        shellDisplay = null;
        shell.release(id);
    }

    @Override public void configureShell(long owner, long surface, long revision,
            int x, int y, int width, int height) {
        command(() -> {
            if (!shell.accepts(owner, surface, revision)) return;
            if (!nativeConfigureShell(handle, surface, x, y, width, height)) {
                releaseShellOutput(owner);
                shellOutput(owner, 0, 0, "Cannot configure Wayland shell surface");
            }
        });
    }

    private void shellOutput(long id, int width, int height, String error) {
        try { owner.shellOutput(id, width, height, error); }
        catch (RemoteException failure) { requestStop(); }
    }

    @Override public void openClient(long request) {
        command(() -> {
            int descriptor = -1;
            if (request > lastClient) {
                lastClient = request;
                descriptor = nativeConnect(handle);
            }
            try (ParcelFileDescriptor connection = descriptor < 0 ? null : ParcelFileDescriptor.adoptFd(descriptor)) {
                owner.client(request, connection, connection == null ? "Cannot create Wayland client connection" : "");
            } catch (RemoteException | IOException error) { requestStop(); }
        });
    }

    private final io.github.mekhontsev.magicdesk.hosted.HostedSocketAdmission incoming =
            new io.github.mekhontsev.magicdesk.hosted.HostedSocketAdmission(handler,
                    this::acceptingClients, this::acceptClientFd);
    private boolean acceptingClients() { return lifecycle.isReady() && handle != 0; }
    private void acceptClientFd(int fd) {
        nativeAcceptClient(handle, fd);
        dispatch("Wayland client dispatch failed");
    }

    @Override public void acceptClient(ParcelFileDescriptor socket) {
        try { lifecycle.checkReady(Binder.getCallingUid()); incoming.offer(socket); }
        catch (RuntimeException error) {
            io.github.mekhontsev.magicdesk.hosted.HostedSocketAdmission.discard(socket);
            throw error;
        }
    }

    @Override public void frameConsumed(long id, long serial) {
        command(() -> {
            Output output = outputs.get(id);
            if (output == null) return;
            var acknowledgement = output.credit.acknowledge(serial);
            if (acknowledgement != FrameCredit.Acknowledgement.STALE)
                nativeFrameConsumed(output.handle, acknowledgement == FrameCredit.Acknowledgement.REFRESH);
        });
    }

    private boolean frameWanted(long pointer) {
        Output output = nativeOutputs.get(pointer);
        return output != null && output.credit.offer() != 0;
    }

    private boolean canRender(long pointer) {
        Output output = nativeOutputs.get(pointer);
        return output != null && output.credit.canRender();
    }

    private void onFrame(long pointer, HardwareBuffer buffer, int descriptor, int fence, int width, int height) {
        try (buffer;
             ParcelFileDescriptor pixels = descriptor < 0 ? null : ParcelFileDescriptor.adoptFd(descriptor);
             ParcelFileDescriptor acquire = fence < 0 ? null : ParcelFileDescriptor.adoptFd(fence)) {
            Output output = nativeOutputs.get(pointer);
            HostedFrame frame = pixels == null && buffer == null ? null : new HostedFrame(buffer, pixels, acquire, width, height);
            if (output != null) owner.frame(output.id, frame == null ? 0 : output.credit.pending(), output.generation, frame);
        } catch (RemoteException | IOException error) { requestStop(); }
    }

    private void onWindow(long id, long parent, byte[] title, byte[] appId, boolean mapped,
            int width, int height, int minWidth, int minHeight, int maxWidth, int maxHeight,
            long requestSerial, boolean fullscreen, long maximizeSerial, boolean maximized,
            long minimizeSerial, boolean minimizeRequested, boolean removed) {
        if (removed) applicationViews.remove(id);
        else applicationViews.add(id);
        if (removed) releaseSurfaceOutputs(id);
        try {
            owner.window(id, parent, new String(title, StandardCharsets.UTF_8),
                    new String(appId, StandardCharsets.UTF_8), mapped, width, height,
                    minWidth, minHeight, maxWidth, maxHeight, requestSerial, fullscreen, maximizeSerial, maximized,
                    minimizeSerial, minimizeRequested, removed);
        } catch (RemoteException error) { requestStop(); }
    }

    private void onTextInput(long pointer, long editor, long revision, byte[] surrounding,
            int cursor, int anchor, int purpose, int hints, boolean caretValid,
            float left, float top, float right, float bottom, boolean inputMethodChange) {
        Output output = nativeOutputs.get(pointer);
        if (output == null) return;
        try { owner.textInput(output.id, editor, revision, surrounding, cursor, anchor, purpose, hints,
                caretValid, left, top, right, bottom, inputMethodChange); }
        catch (RemoteException error) { requestStop(); }
    }
    private void onWindowGesture(long window, int edges) {
        try { owner.windowGesture(window, edges); }
        catch (RemoteException error) { requestStop(); }
    }
    private void onCursor(long pointer, int[] pixels, int width, int height, int hotspotX, int hotspotY, boolean hidden) {
        Output output = nativeOutputs.get(pointer);
        if (output == null) return;
        try { owner.cursor(output.id, pixels, width, height, hotspotX, hotspotY, hidden); }
        catch (RemoteException error) { requestStop(); }
    }

    private void onPointerCapture(long pointer, long serial) {
        Output output = nativeOutputs.get(pointer);
        if (output == null) return;
        try { owner.pointerCapture(output.id, serial); }
        catch (RemoteException error) { requestStop(); }
    }

    private void onShell(long id, byte[] name, boolean mapped, boolean configureNeeded, int layer, int keyboard,
            int anchors, long width, long height, int left, int top, int right, int bottom,
            int exclusiveZone, boolean removed) {
        if (removed) releaseSurfaceOutputs(id);
        WaylandShellSurface surface = removed ? null : new WaylandShellSurface(id, ++shellRevision,
                new String(name, StandardCharsets.UTF_8), mapped, configureNeeded, WaylandShellSurface.layer(layer),
                WaylandShellSurface.keyboard(keyboard), anchors, width, height,
                left, top, right, bottom, exclusiveZone);
        if (!shell.update(shell.owner(), id, surface)) return;
        try { owner.shellSurface(shell.owner(), id, surface); }
        catch (RemoteException error) { requestStop(); }
    }

    private void onGeometry(long id, long revision, boolean mapped, int left, int top, int right, int bottom,
            boolean complete, int[] input, boolean dependents) {
        boolean shellSurface = shell.contains(id);
        if (!shellSurface && !applicationViews.contains(id)) return;
        var geometry = WaylandViewGeometry.fromNative(id, revision, mapped, left, top, right, bottom, complete, input, dependents);
        try { owner.geometry(shellSurface ? shell.owner() : 0, geometry); }
        catch (RemoteException error) { requestStop(); }
    }

    private void releaseSurfaceOutputs(long id) {
        for (int index = outputs.size() - 1; index >= 0; --index) {
            Output output = outputs.valueAt(index);
            if (output.window != id) continue;
            outputs.removeAt(index);
            nativeOutputs.remove(output.handle);
            nativeReleaseOutput(output.handle);
        }
    }

    private void onError(String message) { failed(0, message); requestStop(); }
    private void failed(long id, String message) {
        failed(id, 0, message);
    }
    private void failed(long id, long generation, String message) {
        try { if (owner != null) owner.failed(id, generation, message); }
        catch (RemoteException error) { requestStop(); }
    }

    @Override public void stop() { lifecycle.checkCaller(Binder.getCallingUid()); requestStop(); }

    @Override public void setColorScheme(int value) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.update(value);
    }

    @Override public void notificationAction(int peer, int id, String key) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.notificationAction(peer, id, key);
    }

    @Override public void notificationClosed(int peer, int id, int reason) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.notificationClosed(peer, id, reason);
    }

    @Override public void trayAction(int peer, int id, int action) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.trayAction(peer, id, action);
    }
    @Override public void trayMenuShown(int peer, int id) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.trayMenuShown(peer, id);
    }
    @Override public void trayMenuEvent(int peer, int id, int entry) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.trayMenuEvent(peer, id, entry);
    }
    @Override public void uriOpened(int peer, int request, boolean opened) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.uriOpened(peer, request, opened);
    }

    private interface OwnerCall { void run(IWaylandEvents owner) throws RemoteException; }

    /** Settings helper requests, forwarded to the retaining host, which validates them again. */
    private final class LinuxRequests implements io.github.mekhontsev.magicdesk.hosted.HostedAppearanceBridge.Requests {
        @Override public void openUri(int peer, int request, String uri) {
            // Without a retaining host, nothing can dispatch the address.
            if (!forward(owner -> owner.openUri(peer, request, uri)) && appearance != null)
                appearance.uriOpened(peer, request, false);
        }
        @Override public void postNotification(int peer, io.github.mekhontsev.magicdesk.hosted.HostedNotification notification) {
            forward(owner -> owner.postNotification(peer, notification.id(), notification.urgency(),
                    notification.flags(), notification.timeout(), notification.app(), notification.summary(),
                    notification.body(), notification.actions()));
        }
        @Override public void withdrawNotification(int peer, int id) {
            forward(owner -> owner.withdrawNotification(peer, id));
        }
        @Override public void trayItem(int peer, io.github.mekhontsev.magicdesk.hosted.HostedTrayItem item) {
            byte[] payload = item.encode();
            forward(owner -> owner.trayItem(peer, payload));
        }
        @Override public void trayRemoved(int peer, int id) { forward(owner -> owner.trayRemoved(peer, id)); }
        @Override public void trayMenu(int peer, io.github.mekhontsev.magicdesk.hosted.HostedTrayMenu menu) {
            byte[] payload = menu.encode();
            forward(owner -> owner.trayMenu(peer, payload));
        }
        @Override public void trayPeerClosed(int peer) { forward(owner -> owner.trayPeerClosed(peer)); }
        @Override public void peerClosed(int peer) { forward(owner -> owner.notificationPeerClosed(peer)); }
    }

    private boolean forward(OwnerCall call) {
        IWaylandEvents current;
        synchronized (this) { current = owner; }
        if (current == null || !lifecycle.isReady()) return false;
        try { call.run(current); return true; }
        catch (RemoteException ended) { requestStop(); return false; }
    }

    private void requestStop() {
        incoming.close();
        if (appearance != null) appearance.close();
        handler.post(() -> {
            HostedServerLifecycle.Stop action = lifecycle.stop();
            if (action == HostedServerLifecycle.Stop.EXIT) System.exit(0);
            if (action == HostedServerLifecycle.Stop.NATIVE) shutdown();
        });
    }

    private void shutdown() {
        if (displays != null) displays.unregisterDisplayListener(displayListener);
        contentFiles.close();
        if (eventDescriptor != null) {
            Looper.myQueue().removeOnFileDescriptorEventListener(eventDescriptor.getFileDescriptor());
            try { eventDescriptor.close(); } catch (IOException ignored) { }
            eventDescriptor = null;
        }
        if (handle != 0) { nativeStop(handle); handle = 0; }
        if (measuredFrames > 0) System.out.println("frame_clock samples=" + measuredFrames
                + " dispatchMeanMs=" + dispatchNanos / (measuredFrames * 1e6)
                + " dispatchMaxMs=" + maxDispatchNanos / 1e6
                + " renderMeanMs=" + renderNanos / (measuredFrames * 1e6)
                + " renderMaxMs=" + maxRenderNanos / 1e6);
        System.exit(0);
    }

    private void announce(String phase, String display) {
        android.os.Bundle extras = new android.os.Bundle();
        extras.putBinder("server", this);
        extras.putString("session", session);
        extras.putString("token", token);
        extras.putString("phase", phase);
        extras.putString("display", display);
        if ("ready".equals(phase)) extras.putString("rendererDescription", nativeRendererDescription(handle));
        if ("ready".equals(phase) && "1".equals(System.getenv("MAGICDESK_WAYLAND_GUEST_SOCKET"))) {
            String label = nativeMemoryLabel();
            if (label == null) throw new IllegalStateException("Cannot identify compositor shared-memory access");
            extras.putString("memoryLabel", label);
        }
        context.sendBroadcast(new Intent(ACTION).setPackage(hostPackage).putExtras(extras), null,
                BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + name);
        return value;
    }

    private native long nativeStart(int width, int height, double scale, boolean softwareOnly);
    private static native String nativeMemoryLabel();
    private static native int nativeEventFd(long server);
    private static native int nativeDispatch(long server);
    private static native int nativeConnect(long server);
    private static native void nativeAcceptClient(long server, int fd);
    private static native String nativeSocket(long server);
    private static native String nativeRendererDescription(long server);
    private static native void nativeStop(long server);
    private static native boolean nativeFrameClock(long server, int refresh);
    private static native boolean nativeRefresh(long output, int refresh);
    private static native boolean nativeShellRefresh(long server, int refresh);
    private static native long nativeOpenOutput(long server, long window, int width, int height, double scale);
    private static native boolean nativeResize(long output, int width, int height, double scale);
    private static native boolean nativeViewport(long output, int x, int y, int width, int height);
    private static native boolean nativeSetVisible(long output, boolean visible);
    private static native void nativeReleaseOutput(long output);
    private static native void nativeFrameConsumed(long output, boolean refresh);
    private static native void nativeFocus(long output, boolean focused);
    private static native boolean nativeScale(long output, double scale);
    private static native long nativeBorrowDependents(long output);
    private static native void nativePointer(long output, double x, double y);
    private static native void nativeTouch(long output, int contact, int phase, double x, double y);
    private static native void nativeTouchFrame(long output);
    private static native void nativeCancelTouch(long output);
    private static native void nativePointerCapture(long output, long serial, boolean captured);
    private static native void nativeRelative(long output, long serial, double dx, double dy);
    private static native void nativeButton(long output, double x, double y, int button, boolean down);
    private static native void nativeScroll(long output, double x, double y, double horizontal, double vertical);
    private static native void nativeKey(long output, int androidKey, int scanCode, boolean down);
    private static native void nativeText(long output, long editor, byte[] utf8, boolean composing, int cursor);
    private static native void nativeEditText(long output, long editor, long revision, int before, int after, byte[] text, boolean composing, int cursor);
    private static native void nativeCloseWindow(long server, long window, boolean force);
    private static native void nativeConfirmFullscreen(long server, long window, long serial, boolean fullscreen);
    private static native void nativeConfirmMaximized(long server, long window, long serial, boolean maximized);
    private static native void nativeConfirmMinimize(long server, long window, long serial);
    private static native void nativeContentEnable(long server, boolean active);
    private static native boolean nativeContentPublish(long server, int channel, long id, String types);
    private static native void nativeContentRead(long server, int channel, long id, long request, String type);
    private static native void nativeContentReply(long server, long request, int fd);
    private static native void nativeDrag(long server, long output, int action, long offer, double x, double y, boolean accepted);
    private static native boolean nativeShellOutput(long server, int width, int height);
    private static native boolean nativeToplevel(long server, long id, byte[] title, byte[] appId,
            boolean active, boolean maximized, boolean fullscreen, boolean minimized, boolean removed);
    private static native boolean nativeConfigureShell(long server, long surface, int x, int y, int width, int height);
}
