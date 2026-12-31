package io.github.mekhontsev.magicdesk;

import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;

/** A private display outlives its output. Never resolve a replacement service for a live ID. */
final class ApplicationDisplay implements AutoCloseable {
    private final IShellCommandService service;
    private final AndroidWindowDropActivity.Ticket owner = new AndroidWindowDropActivity.Ticket();
    private final IBinder.DeathRecipient death;
    private final DesktopDisplayInfo source;
    private boolean closed;

    ApplicationDisplay(IShellCommandService service, VirtualDisplaySpec spec, Runnable disconnected)
            throws RemoteException {
        if (spec.protectedContent || spec.alwaysUnlocked) throw new IllegalArgumentException("Invalid window policy");
        this.service = service;
        death = disconnected::run;
        service.asBinder().linkToDeath(death, 0);
        try {
            source = service.createVirtualDisplay(spec.width, spec.height, spec.densityDpi, false, false, true, owner);
        } catch (RemoteException | RuntimeException | Error error) {
            service.asBinder().unlinkToDeath(death, 0);
            throw error;
        }
    }

    int id() { return source.id; }
    boolean present() throws RemoteException { return service.hasWindowDisplay(source.id, source.uniqueId, owner); }
    boolean contains(int displayId) { return source.id == displayId; }

    void prepareDrop(AndroidWindowDrag drag, android.os.Handler worker, Runnable start) {
        owner.prepare(source.id, drag, worker, start);
        try { service.prepareWindowDrop(source.id, source.uniqueId, owner); }
        catch (RemoteException | RuntimeException error) {
            android.util.Log.w("AndroidWindows", "No Android drag receiver", error);
            owner.unavailable();
        }
    }

    boolean receiver(int taskId) { return owner.owns(taskId); }

    void deliver(int taskId, android.content.Intent content) throws RemoteException {
        service.deliverWindowContent(source.id, source.uniqueId, owner, taskId, content);
    }

    void start(AndroidWindowTarget target, IWindowDisplayObserver observer)
            throws RemoteException, java.io.IOException {
        var task = target.task();
        if (task == null) {
            service.startWindowActivity(source.id, source.uniqueId, owner, target.component(), target.builtIn(),
                    -1, "", -1, observer);
            return;
        }
        var original = DesktopDisplayCatalog.require(task.displayId, null);
        ApplicationTaskPlacement.release(ApplicationTaskPlacement.requireLive(task));
        service.startWindowActivity(source.id, source.uniqueId, owner, target.component(), null,
                original.id, original.uniqueId, task.taskId, observer);
    }

    void resize(VirtualDisplaySpec spec) throws RemoteException {
        service.resizeWindowDisplay(source.id, source.uniqueId, owner, spec.width, spec.height, spec.densityDpi);
    }

    IDisplayViewer viewer(DesktopDisplayInfo output) throws RemoteException {
        return service.openDisplayViewer(source.id, source.uniqueId, output.id, output.uniqueId,
                true, owner, new Binder());
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        owner.close();
        try { service.removeVirtualDisplay(source.id, source.uniqueId, owner); }
        catch (RemoteException error) { android.util.Log.w("MagicDeskDisplays", "Display service lost", error); }
        finally { service.asBinder().unlinkToDeath(death, 0); }
    }
}
