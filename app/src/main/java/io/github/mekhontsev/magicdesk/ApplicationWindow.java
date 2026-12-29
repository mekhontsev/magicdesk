package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import java.io.IOException;
import java.util.function.Consumer;

/** Private application task, independent of its presentation. All transitions run on its owner's looper. */
abstract class ApplicationWindow implements AutoCloseable {
    final Handler handler;
    final AndroidWindowTarget grant;
    final Consumer<Throwable> end;
    private final Runnable ready;
    private final java.util.function.IntConsumer fullscreen;
    private int immersive;
    int observedTask = -1;
    boolean started, suspended, closed;
    ApplicationDisplay display;
    private AppPresentationProfileStore.Watch profileWatch;
    private AppPresentationProfile profile;
    private VirtualDisplaySpec requested;
    VirtualDisplaySpec size;

    ApplicationWindow(Handler handler, AndroidWindowTarget grant, Consumer<Throwable> end,
            Runnable ready, java.util.function.IntConsumer fullscreen) {
        this.handler = handler;
        this.grant = grant;
        this.end = end;
        this.ready = ready;
        this.fullscreen = fullscreen;
    }

    final void configure(VirtualDisplaySpec spec) throws Exception {
        if (closed) return;
        requested = spec;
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
            grant.revalidate();
            display = DisplayOperations.openWindow(size, grant, () -> handler.post(
                    () -> end.accept(new IOException("Display service disconnected"))));
            prepare();
            return;
        }
        boolean pixelsChanged = size.width != next.width || size.height != next.height;
        if (!pixelsChanged && size.densityDpi == next.densityDpi) return;
        beforeResize();
        display.resize(next);
        size = next;
        resized(pixelsChanged);
    }

    void prepare() throws Exception { startApp(); }
    void beforeResize() throws Exception { }
    abstract void resized(boolean pixelsChanged) throws Exception;
    abstract void syncViewer() throws Exception;
    abstract void releaseOutput();

    final void startApp() throws Exception {
        if (closed) return;
        grant.revalidate();
        display.start(grant, new IWindowDisplayObserver.Stub() {
            @Override public void changed(int taskId, int userId, String name, int immersive) {
                handler.post(() -> observe(taskId, userId, name, immersive));
            }
            @Override public void failed(String reason) {
                handler.post(() -> end.accept(new IOException(reason)));
            }
            @Override public void suspended() {
                handler.post(ApplicationWindow.this::suspend);
            }
        });
    }

    private void suspend() {
        if (closed || !started || suspended) return;
        suspended = true;
        try {
            syncViewer();
        } catch (Exception | LinkageError error) { end.accept(error); }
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

    @Override public final void close() {
        if (closed) return;
        closed = true;
        if (profileWatch != null) profileWatch.close();
        try { releaseOutput(); }
        finally { if (display != null) display.close(); }
    }
}
