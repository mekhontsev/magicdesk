package io.github.mekhontsev.magicdesk;

import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import java.io.Closeable;

/** Task identity only. No workspace, window-geometry sampler or task controller. */
final class WindowTaskObservation {
    private record Top(int taskId, int userId, String packageName) { }
    private static final Top EMPTY = new Top(-1, -1, "");
    private final IWindowDisplayObserver observer;
    private Top last;

    private WindowTaskObservation(IWindowDisplayObserver observer) { this.observer = observer; }

    static Closeable open(int displayId, IWindowDisplayObserver observer) throws ReflectiveOperationException {
        var watch = new WindowTaskObservation(observer);
        Object service = HiddenTaskApi.getService();
        return FrameworkTaskEvents.observeChanges(service, new Handler(Looper.getMainLooper()),
                () -> watch.read(service, displayId), watch::failed);
    }

    private synchronized void read(Object service, int displayId) throws ReflectiveOperationException {
        var tasks = HiddenTaskApi.getTasks(service, displayId, 1);
        Top top = EMPTY;
        if (!tasks.isEmpty()) {
            Object task = tasks.get(0);
            var component = HiddenTaskApi.getTaskTopActivity(task);
            if (component != null) top = new Top(HiddenTaskApi.getTaskId(task),
                    HiddenTaskApi.getTaskUserId(task), component.getPackageName());
        }
        if (top.equals(last)) return;
        try { observer.changed(top.taskId, top.userId, top.packageName); }
        catch (RemoteException error) { throw new IllegalStateException("Window observer disconnected", error); }
        last = top;
    }

    private void failed(Exception error) {
        try { observer.failed(error.toString()); }
        catch (RemoteException ignored) { /* Owner death retires the display and listener. */ }
    }
}
