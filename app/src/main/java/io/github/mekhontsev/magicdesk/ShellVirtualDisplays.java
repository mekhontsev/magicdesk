package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.IBinder;
import android.os.RemoteException;
import android.view.Display;

import java.util.LinkedHashMap;
import java.util.Map;

/** Owns display tokens independently of HOME, tasks, and desktop sessions. */
final class ShellVirtualDisplays implements AutoCloseable {
    private final Context mContext;
    private final Map<Integer, Entry> mDisplays = new LinkedHashMap<>();
    private final java.util.List<ShellDisplayViewer> mViewers = new java.util.ArrayList<>();
    private boolean mClosed;

    ShellVirtualDisplays(final Context context) { mContext = context; }

    synchronized AutoCloseable keepAwake(int displayId, String uniqueId, IBinder owner) {
        final Entry entry = mDisplays.get(displayId);
        if (entry == null || !entry.owner.equals(owner)) {
            throw new IllegalArgumentException("display is not owned by this client");
        }
        boolean valid = false;
        for (DesktopDisplayInfo info : list()) {
            if (info.id == displayId && info.uniqueId.equals(uniqueId)) valid = true;
        }
        if (!valid) throw new IllegalArgumentException("display identity changed");
        return entry.display.keepAwake();
    }

    synchronized DesktopDisplayInfo create(final VirtualDisplaySpec spec, boolean privateWindow, final IBinder owner) {
        requireOpen();
        if (owner == null) {
            throw new IllegalArgumentException("virtual display owner is required");
        }
        try {
            final FrameworkVirtualDisplayApi api = FrameworkRuntime.current().virtualDisplays();
            final FrameworkVirtualDisplayApi.OwnedDisplay display =
                    api.create(ShellIdentityContext.create(mContext), spec, privateWindow);
            try {
                final DesktopDisplayInfo info = api.describe(display.getDisplay(), true);
                final IBinder.DeathRecipient death = () -> releaseOwner(info.id, owner);
                final Entry entry = new Entry(display, owner, death, privateWindow);
                owner.linkToDeath(death, 0);
                try { mDisplays.put(info.id, entry); }
                catch (RuntimeException | Error error) {
                    ResourceCleanup.rollback(error, entry::unlink);
                    throw error;
                }
                return info;
            } catch (RemoteException | ReflectiveOperationException | RuntimeException | Error error) {
                ResourceCleanup.rollback(error, display::release);
                throw error;
            }
        } catch (RemoteException | ReflectiveOperationException
                | android.content.pm.PackageManager.NameNotFoundException error) {
            throw new IllegalStateException("cannot create virtual display: " + error, error);
        }
    }

    synchronized DesktopDisplayInfo[] list() {
        return catalog(null);
    }

    /** The public catalog deliberately hides live private displays. Check both ownership and Android. */
    synchronized boolean hasWindow(int id, String uniqueId, IBinder owner) {
        if (mDisplays.containsKey(id)) {
            if (!requireOwned(id, uniqueId, owner).privateWindow)
                throw new IllegalArgumentException("not a private window display");
            return true;
        }
        // Android can still report the display after VirtualDisplay.release() returned.
        for (var display : catalog(owner)) {
            if (display.id == id && uniqueId.equals(display.uniqueId)) return true;
        }
        return false;
    }

    private DesktopDisplayInfo[] catalog(IBinder owner) {
        try {
            final DisplayManager manager = ShellIdentityContext.create(mContext)
                    .getSystemService(DisplayManager.class);
            if (manager == null) {
                throw new IllegalStateException("display service unavailable");
            }
            final Display[] displays = manager.getDisplays();
            final DesktopDisplayInfo[] result = new DesktopDisplayInfo[displays.length];
            final FrameworkVirtualDisplayApi api = FrameworkRuntime.current().virtualDisplays();
            int count = 0;
            for (Display display : displays) {
                Entry entry = mDisplays.get(display.getDisplayId());
                if (entry != null && entry.privateWindow && !entry.owner.equals(owner)) continue;
                result[count++] = api.describe(display, entry != null);
            }
            return count == result.length ? result : java.util.Arrays.copyOf(result, count);
        } catch (ReflectiveOperationException
                | android.content.pm.PackageManager.NameNotFoundException error) {
            throw new IllegalStateException("cannot read display catalog: " + error, error);
        }
    }

    private Entry requireOwned(final int displayId, final String uniqueId, final IBinder owner) {
        final Entry entry = mDisplays.get(displayId);
        if (entry == null || !entry.owner.equals(owner)) {
            throw new IllegalArgumentException("display is not owned by this client");
        }
        try {
            if (!FrameworkRuntime.current().virtualDisplays()
                    .describe(entry.display.getDisplay(), true).uniqueId.equals(uniqueId)) {
                throw new IllegalArgumentException("display identity changed");
            }
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot verify virtual display identity", error);
        }
        return entry;
    }

    synchronized void resizeWindow(int displayId, String uniqueId, IBinder owner, VirtualDisplaySpec spec) {
        Entry entry = requireOwned(displayId, uniqueId, owner);
        if (!entry.privateWindow) throw new IllegalArgumentException("not a private window display");
        entry.display.resize(spec);
    }

    synchronized void prepareDrop(int displayId, String uniqueId, IBinder owner) {
        Entry entry = requireOwned(displayId, uniqueId, owner);
        if (!entry.privateWindow || entry.observation != null)
            throw new IllegalStateException("Not a new application display");
        var intent = AndroidWindowDropActivity.intent(mContext, owner);
        try {
            FrameworkUserApi.startShellActivity(intent, FrameworkUserApi.clientUserId(mContext),
                    FrameworkActivityLaunchApi.options(displayId, true, null).toBundle());
        } catch (ReflectiveOperationException e) {
            throw FailureDiagnostics.binderFailure("cannot prepare window drop", e);
        }
    }

    synchronized void watchWindow(int displayId, String uniqueId, IBinder owner, IWindowDisplayObserver observer) {
        Entry entry = requireOwned(displayId, uniqueId, owner);
        if (!entry.privateWindow || entry.observation != null) throw new IllegalStateException("Invalid window watch");
        try {
            entry.observation = WindowTaskObservation.open(displayId, observer);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot observe window tasks", error);
        }
    }

    synchronized void borrowWindow(int displayId, String uniqueId, IBinder owner, android.content.ComponentName activity,
            int sourceDisplayId, String sourceUniqueId, int taskId) {
        Entry entry = requireOwned(displayId, uniqueId, owner);
        if (!entry.privateWindow || entry.observation == null || entry.task != null || sourceDisplayId == displayId)
            throw new IllegalStateException("Invalid window transfer");
        try {
            DesktopDisplayCatalog.require(list(), sourceDisplayId, sourceUniqueId);
            entry.task = new WindowTaskLease(displayId, sourceDisplayId, sourceUniqueId, taskId,
                    FrameworkUserApi.clientUserId(mContext), activity);
            entry.task.moveIn();
        } catch (ReflectiveOperationException | java.io.IOException error) {
            throw new IllegalStateException("Cannot transfer application window", error);
        }
    }

    synchronized void deliver(int displayId, String uniqueId, IBinder owner, int taskId, android.content.Intent intent) {
        Entry entry = requireOwned(displayId, uniqueId, owner);
        if (!entry.privateWindow || entry.observation == null || taskId < 0 || intent.getComponent() == null)
            throw new IllegalStateException("Not a live application window");
        int userId = FrameworkUserApi.clientUserId(mContext);
        String name = intent.getComponent().getPackageName();
        try {
            WindowTaskObservation.requireTop(displayId, taskId, userId, name);
            var options = FrameworkActivityLaunchApi.options(displayId, true, null);
            FrameworkActivityLaunchApi.setTask(options, taskId);
            FrameworkUserApi.startShellActivity(intent, userId, options.toBundle());
            WindowTaskObservation.requireTop(displayId, taskId, userId, name);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot deliver to application window", error);
        }
    }

    private void release(Entry entry) {
        entry.unwatch();
        if (entry.task != null) {
            try { entry.task.returnTask(list()); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException("Cannot return application", error); }
            entry.task = null;
        } else if (entry.privateWindow) {
            // Closing the entire Linux session can also close the viewer in
            // a WM transition. Borrowed tasks already commit their return.
            try { FrameworkWindowCommitBarrier.awaitSystemTransitions(); }
            catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot settle application window", error);
            }
        }
        entry.display.release();
    }

    synchronized void remove(final int displayId, final String uniqueId, final IBinder owner) {
        final Entry entry = requireOwned(displayId, uniqueId, owner);
        closeViewer(displayId);
        release(entry);
        mDisplays.remove(displayId);
        entry.unlink();
    }

    private synchronized void releaseOwner(final int id, final IBinder owner) {
        final Entry entry = mDisplays.get(id);
        if (entry != null && entry.owner.equals(owner)) {
            ResourceCleanup.run(() -> closeViewer(id), () -> release(entry));
            mDisplays.remove(id);
        }
    }

    @Override public synchronized void close() {
        if (mClosed) return;
        mClosed = true;
        try {
            ResourceCleanup.run(() -> ResourceCleanup.all(mViewers, ShellDisplayViewer::close, null),
                    () -> ResourceCleanup.all(mDisplays.values(),
                            entry -> ResourceCleanup.run(() -> release(entry), entry::unlink), null));
        } finally {
            mViewers.clear();
            mDisplays.clear();
        }
    }

    private void requireOpen() {
        if (mClosed) throw new IllegalStateException("virtual display manager is closed");
    }

    synchronized IDisplayViewer openViewer(int sourceId, String sourceUniqueId,
            int outputId, String outputUniqueId, boolean direct, IBinder displayOwner, IBinder viewerOwner) {
        requireOpen();
        final Entry entry = mDisplays.get(sourceId);
        if (entry != null && !entry.owner.equals(displayOwner)) {
            throw new IllegalArgumentException("virtual source belongs to another client");
        }
        if (direct && entry == null) throw new IllegalArgumentException("direct output requires an owned virtual source");
        DesktopDisplayInfo source = null;
        DesktopDisplayInfo output = null;
        final DesktopDisplayInfo[] catalog = catalog(displayOwner);
        for (DesktopDisplayInfo display : catalog) {
            if (display.id == sourceId && display.uniqueId.equals(sourceUniqueId)) source = display;
            if (display.id == outputId && display.uniqueId.equals(outputUniqueId)) output = display;
        }
        if (source == null || output == null || sourceId == outputId || viewerOwner == null) {
            throw new IllegalArgumentException("invalid or disconnected viewer endpoint");
        }
        source.requirePresentationOutput(output);
        // Presentation edges are output -> source. A cycle would feed the
        // viewer's own window back into itself, even though all IDs are valid.
        final java.util.List<DisplayPresentationGraph.Edge> edges = new java.util.ArrayList<>();
        mViewers.removeIf(ShellDisplayViewer::isClosed);
        for (ShellDisplayViewer viewer : mViewers) {
            if (direct && viewer.direct && viewer.sourceDisplayId() == sourceId) {
                throw new IllegalStateException("source already has a direct output");
            }
            edges.add(new DisplayPresentationGraph.Edge(viewer.outputDisplayId, viewer.sourceDisplayId()));
        }
        edges.add(new DisplayPresentationGraph.Edge(outputId, sourceId));
        DisplayPresentationGraph.requireAcyclic(edges, java.util.Arrays.stream(catalog)
                .filter(d -> "overlay".equals(d.source)).map(d -> d.id).toList());
        try {
            final DisplayPresentationSurface presentation = !direct
                    ? FrameworkRuntime.current().displayMirror().create(sourceId)
                    : new DisplayPresentationSurface() {
                        @Override public void attach(android.view.Surface surface,
                                android.view.SurfaceControl parent) { entry.display.present(surface); }
                        @Override public void close() { entry.display.detachViewer(); }
                    };
            final ShellDisplayViewer viewer = new ShellDisplayViewer(
                    entry == null ? presentation : entry.display.presentation(presentation),
                    sourceId, outputId, direct, viewerOwner);
            mViewers.add(viewer);
            return viewer;
        } catch (RemoteException | ReflectiveOperationException error) {
            throw new IllegalStateException("could not open display presentation", error);
        }
    }

    private void closeViewer(int displayId) {
        for (ShellDisplayViewer viewer : new java.util.ArrayList<>(mViewers)) {
            if (viewer.sourceDisplayId() == displayId || viewer.outputDisplayId == displayId) closeViewer(viewer);
        }
        mViewers.removeIf(ShellDisplayViewer::isClosed);
    }

    private void closeViewer(ShellDisplayViewer viewer) {
        try { viewer.close(); }
        catch (RuntimeException error) { android.util.Log.w("MagicDeskDisplays", "Viewer cleanup failed", error); }
    }

    private static final class Entry {
        final FrameworkVirtualDisplayApi.OwnedDisplay display;
        final IBinder owner;
        final IBinder.DeathRecipient death;
        final boolean privateWindow;
        java.io.Closeable observation;
        WindowTaskLease task;
        Entry(final FrameworkVirtualDisplayApi.OwnedDisplay display,
                final IBinder owner, final IBinder.DeathRecipient death, boolean privateWindow) {
            this.display = display;
            this.owner = owner;
            this.death = death;
            this.privateWindow = privateWindow;
        }
        void unwatch() {
            if (observation == null) return;
            try { observation.close(); }
            catch (java.io.IOException | RuntimeException error) {
                android.util.Log.w("MagicDeskDisplays", "Window task listener cleanup failed", error);
            }
            observation = null;
        }
        void unlink() {
            unwatch();
            owner.unlinkToDeath(death, 0);
        }
    }
}
