package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import java.io.Closeable;

/** Task identity and optional insets from the same event. No workspace, window-geometry sampler or task controller. */
final class WindowTaskObservation {
    private record Top(int taskId, int userId, String packageName, int immersive) { }
    private static final Top EMPTY = new Top(-1, -1, "", -1);
    private final IWindowDisplayObserver observer;
    private Top last;

    private WindowTaskObservation(IWindowDisplayObserver observer) { this.observer = observer; }

    static Closeable open(int displayId, IWindowDisplayObserver observer) throws ReflectiveOperationException {
        var watch = new WindowTaskObservation(observer);
        Object service = HiddenTaskApi.getService();
        return FrameworkTaskEvents.observeChanges(service, new Handler(Looper.getMainLooper()),
                () -> watch.read(service, displayId), watch::failed);
    }

    private static Top top(Object service, int displayId, boolean includeInsets) throws ReflectiveOperationException {
        var tasks = HiddenTaskApi.getTasks(service, displayId, 1);
        if (!tasks.isEmpty()) {
            Object task = tasks.get(0);
            var component = HiddenTaskApi.getTaskTopActivity(task);
            if (component != null) return new Top(HiddenTaskApi.getTaskId(task),
                    HiddenTaskApi.getTaskUserId(task), component.getPackageName(), includeInsets ? immersive(task) : -1);
        }
        return EMPTY;
    }

    static void requireTop(int displayId, int taskId, int userId, String packageName) throws ReflectiveOperationException {
        var current = top(HiddenTaskApi.getService(), displayId, false);
        if (current.taskId != taskId || current.userId != userId || !packageName.equals(current.packageName))
            throw new IllegalStateException("Application window changed");
    }

    private synchronized void read(Object service, int displayId) throws ReflectiveOperationException {
        Top top = top(service, displayId, true);
        if (top.equals(last)) return;
        try { observer.changed(top.taskId, top.userId, top.packageName, top.immersive); }
        catch (RemoteException error) { throw new IllegalStateException("Window observer disconnected", error); }
        last = top;
    }

    private static int immersive(Object task) {
        try {
            Integer types = FrameworkWindowingCompat.current().readRequestedVisibleTypes(task);
            return types == null ? -1 : FrameworkTaskObservationSource.isRequestingImmersive(types) ? 1 : 0;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return -1;
        }
    }

    private void failed(Exception error) {
        try { observer.failed(error.toString()); }
        catch (RemoteException ignored) { /* Owner death retires the display and listener. */ }
    }
}
