package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DisplayMirrorLeaseRegistryTest {
    @Test public void mirrorsShareSourcesWithoutTakingDirectSurfacesAndCleanupUsesBothEndpoints() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                interface IBinder { }
                static class Owner implements IBinder { }
                static class RemoteException extends Exception { }
                interface IDisplayViewer { }
                static class android {
                    static class view { static class Surface { } static class SurfaceControl { } }
                    static class util { static class Log { static void w(String t, String m, Throwable e) { } } }
                }
                interface DisplayPresentationSurface {
                    void attach(android.view.Surface surface, android.view.SurfaceControl parent);
                    void close();
                }
                static class Presentation implements DisplayPresentationSurface {
                    int attaches, closes;
                    public void attach(android.view.Surface s, android.view.SurfaceControl p) { attaches++; }
                    public void close() { closes++; }
                }
                static class Display {
                    int directAttaches, directDetaches, wraps, releases;
                    boolean failRelease;
                    void release() { releases++; if (failRelease) throw new IllegalStateException("display"); }
                    void present(android.view.Surface s) { directAttaches++; }
                    void detachViewer() { directDetaches++; }
                    DisplayPresentationSurface presentation(DisplayPresentationSurface p) { wraps++; return p; }
                }
                static class Entry {
                    final IBinder owner;
                    final Display display = new Display();
                    boolean privateWindow;
                    WindowTaskLease task;
                    int unlinks, unwatches;
                    void unwatch() { unwatches++; }
                    void unlink() { unlinks++; }
                    Entry(IBinder owner) { this.owner = owner; }
                }
                static class FrameworkWindowCommitBarrier {
                    static int calls;
                    static boolean fail;
                    static void awaitSystemTransitions() throws ReflectiveOperationException {
                        calls++;
                        if (fail) throw new ReflectiveOperationException();
                    }
                }
                static class WindowTaskLease {
                    final Entry entry;
                    boolean fail;
                    int attempts;
                    WindowTaskLease(Entry entry) { this.entry = entry; }
                    void returnTask(DesktopDisplayInfo[] catalog) throws ReflectiveOperationException {
                        attempts++;
                        check(entry.unwatches > 0 && entry.display.releases == 0, "return out of order");
                        if (fail) throw new ReflectiveOperationException();
                    }
                }
                static class DesktopDisplayInfo {
                    final int id; final String uniqueId, source = "virtual";
                    DesktopDisplayInfo(int id) { this.id = id; uniqueId = "display:" + id; }
                    void requirePresentationOutput(DesktopDisplayInfo out) { }
                }
                static class ShellDisplayViewer implements IDisplayViewer {
                    final int source, outputDisplayId;
                    final boolean direct;
                    final DisplayPresentationSurface surface;
                    boolean closed;
                    ShellDisplayViewer(DisplayPresentationSurface p, int s, int o, boolean direct, IBinder owner)
                            throws RemoteException { surface = p; source = s; outputDisplayId = o; this.direct = direct; }
                    boolean isClosed() { return closed; }
                    int sourceDisplayId() { return source; }
                    void close() { if (!closed) { closed = true; surface.close(); } }
                }
                static class FrameworkRuntime {
                    static final List<Presentation> mirrors = new ArrayList<>();
                    static FrameworkRuntime current() { return new FrameworkRuntime(); }
                    FrameworkRuntime displayMirror() throws ReflectiveOperationException { return this; }
                    DisplayPresentationSurface create(int id) {
                        var mirror = new Presentation(); mirrors.add(mirror); return mirror;
                    }
                }
                final Map<Integer, Entry> mDisplays = new LinkedHashMap<>();
                final List<ShellDisplayViewer> mViewers = new ArrayList<>();
                boolean mClosed;
                DesktopDisplayInfo[] list() { return catalog(null); }
                DesktopDisplayInfo[] catalog(IBinder owner) {
                    return new DesktopDisplayInfo[]{new DesktopDisplayInfo(0), new DesktopDisplayInfo(1),
                            new DesktopDisplayInfo(2), new DesktopDisplayInfo(3)};
                }
                static void rejects(Runnable r) {
                    boolean rejected = false;
                    try { r.run(); } catch (IllegalStateException | IllegalArgumentException expected) { rejected = true; }
                    check(rejected, "invalid binding accepted");
                }
                ShellDisplayViewer open(int source, int output, boolean direct, IBinder owner) {
                    return (ShellDisplayViewer) openViewer(source, "display:" + source, output,
                            "display:" + output, direct, owner, new Owner());
                }
                public static void verify() {
                    Fixture f = new Fixture(); Owner owner = new Owner();
                    Entry borrowed = new Entry(owner);
                    borrowed.privateWindow = true;
                    var lease = borrowed.task = new WindowTaskLease(borrowed);
                    lease.fail = true;
                    rejects(() -> f.release(borrowed));
                    check(borrowed.display.releases == 0 && borrowed.task == lease, "lost a borrowed task");
                    lease.fail = false;
                    f.release(borrowed);
                    check(borrowed.task == null && lease.attempts == 2 && borrowed.display.releases == 1,
                            "retry did not return task before removing source");
                    check(FrameworkWindowCommitBarrier.calls == 0, "double commit on task return");
                    Entry app = new Entry(owner);
                    app.privateWindow = true;
                    FrameworkWindowCommitBarrier.fail = true;
                    rejects(() -> f.release(app));
                    check(app.display.releases == 0, "removed display mid-transition");
                    FrameworkWindowCommitBarrier.fail = false;
                    f.release(app);
                    check(app.display.releases == 1 && FrameworkWindowCommitBarrier.calls == 2,
                            "app display not retired after commit");
                    Entry first = new Entry(owner), second = new Entry(owner);
                    f.mDisplays.put(1, first); f.mDisplays.put(2, second);
                    var primary = f.open(1, 0, true, owner);
                    var mirror = f.open(1, 0, false, owner);
                    var another = f.open(1, 3, false, owner);
                    var peer = f.open(2, 0, false, owner);
                    primary.surface.attach(null, null); mirror.surface.attach(null, null);
                    check(first.display.directAttaches == 1 && FrameworkRuntime.mirrors.size() == 3,
                            "owned mirror replaced direct Surface instead of using mirror API");
                    rejects(() -> f.open(1, 3, true, owner));
                    rejects(() -> f.open(3, 0, true, owner));
                    rejects(() -> f.open(1, 0, false, new Owner()));
                    rejects(() -> f.open(0, 1, false, owner));
                    mirror.close();
                    check(!primary.closed && first.display.directDetaches == 0, "mirror closed primary output");
                    f.open(1, 0, false, owner);
                    f.closeViewer(3);
                    check(another.closed && !primary.closed && !peer.closed, "output cleanup closed unrelated leases");
                    f.closeViewer(1);
                    check(primary.closed && first.display.directDetaches == 1 && !peer.closed,
                            "source cleanup did not isolate its leases");
                    check(f.mViewers.size() == 1, "closed leases retained in live registry");
                    first.display.failRelease = true;
                    rejects(f::close);
                    check(peer.closed && f.mViewers.isEmpty() && f.mDisplays.isEmpty(), "shutdown retained owners");
                    check(first.unlinks == 1 && second.unlinks == 1 && second.display.releases == 1,
                            "one failure stranded independent tokens");
                    f.close();
                    check(first.display.releases == 1, "shutdown repeated terminal cleanup");
                    check(FrameworkWindowCommitBarrier.calls == 2, "public display used private window barrier");
                    rejects(() -> f.open(3, 0, false, owner));
                }
                """ + RuntimeSourceFixture.topLevelMethods("ShellVirtualDisplays",
                        "openViewer", "closeViewer", "close", "release", "requireOpen"),
                "DisplayPresentationGraph", "ResourceCleanup");
    }
}
