package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class AndroidWindowTest {
    @Test public void capsuleWindowsRequireAnExplicitGrantForAWholeDesktop() throws Exception {
        RuntimeSourceFixture.verify("""
                static class GraphicalSessions {
                    record Session(boolean desktop, boolean application) {}
                }
                static class AndroidWindowService {
                """ + RuntimeSourceFixture.methods("AndroidWindowService", "supports") + """
                }
                """ + RuntimeSourceFixture.nestedClass("LinuxConnections", "Access") + """
                public static void verify() {
                    var desktop = new GraphicalSessions.Session(true, false);
                    var windows = new Access(true, false, false, true);
                    windows.validate(desktop);
                    for (var session : new GraphicalSessions.Session[]{null,
                            new GraphicalSessions.Session(true, true), new GraphicalSessions.Session(false, true)}) {
                        new Access(true, false, false, false).validate(session);
                        try {
                            windows.validate(session);
                            throw new AssertionError("admitted a window without a desktop");
                        } catch (IllegalArgumentException expected) {}
                    }
                    try {
                        new Access(false, true, true, true).validate(desktop);
                        throw new AssertionError("other capabilities implied display access");
                    } catch (IllegalArgumentException expected) {}
                }
                """);
    }

    @Test public void onlyAnActiveDropTargetCanOccludeAnotherUid() throws Exception {
        RuntimeSourceFixture.verify("""
                static class LayoutParams {
                    static final int FLAG_NOT_TOUCHABLE = 16;
                    int flags = 8;
                    float alpha = 1f;
                }
                static class Window {
                    final LayoutParams attrs = new LayoutParams();
                    int updates;
                    LayoutParams getAttributes() { return attrs; }
                    void setAttributes(LayoutParams p) {
                        check((p.flags & 8) != 0, "lost non-focusable flag");
                        check((p.flags & 16) == 0 ? p.alpha == 1f : p.alpha == 0f, "partial update");
                        updates++;
                    }
                }
                """ + RuntimeSourceFixture.methods("AndroidWindowDropActivity", "setReceiving") + """
                public static void verify() {
                    var window = new Window();
                    for (boolean held : new boolean[]{false, true, false}) {
                        setReceiving(window, held);
                        check(window.attrs.flags == (held ? 8 : 24), "touchability");
                        check(window.attrs.alpha == (held ? 1f : 0f), "window opacity");
                    }
                    check(window.updates == 3, "publish both attributes together");
                }
                """);
    }

    @Test public void exportNeedsBothTheViewerReleaseAndTheLinuxDrop() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.nestedClass("AndroidWindowDrag", "Gate") + """
            public static void verify() {
                for (boolean viewerFirst : new boolean[]{true, false}) {
                    var gate = new Gate();
                    check(!gate.enter() && !gate.committed(), "early hover committed a drop");
                    check(!(viewerFirst ? gate.release() : gate.request()), "one side routed a drop");
                    check(!(viewerFirst ? gate.release() : gate.request()), "duplicate replaced missing side");
                    check(!gate.routed() && !gate.enter(), "target accepted before handoff");
                    check(viewerFirst ? gate.request() : gate.release(), "missing handoff");
                    check(!gate.release() && !gate.request(), "second handoff");
                    check(gate.enter() && gate.committed() && !gate.enter(), "expected exactly one up");
                }
            }
            """);
    }

    @Test public void aTransientTaskSuspendsUntilOneFreshCommittedSample() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.nestedClass("WindowTaskObservation", "Top") + """
                static final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
                static class ForkJoinPool { static Executor commonPool() { return jobs::add; } }
                static class FrameworkWindowCommitBarrier {
                    static int commits;
                    static void awaitSystemTransitions() { commits++; }
                }
                static class RemoteException extends Exception {}
                final List<Integer> events = new ArrayList<>();
                final Fixture observer = this;
                boolean settling, closed;
                Top last, active;
                Top top(Object service, int display, boolean insets) { return active; }
                void suspended() throws RemoteException { events.add(-1); }
                void changed(int id, int user, String name, int mode) throws RemoteException { events.add(id); }
                void failed(Exception e) { throw new AssertionError(e); }
                """ + RuntimeSourceFixture.methods("WindowTaskObservation", "read", "settle") + """
                void show(Top task) throws Exception { active = task; read(this, 90); }
                public static void verify() throws Exception {
                    var original = new Top(5, 10, "app", 0);
                    var handler = new Top(6, 10, "app", 1);
                    for (Top result : List.of(original, handler)) {
                        var f = new Fixture();
                        f.show(original);
                        f.show(handler);
                        f.show(result);
                        check(f.events.equals(List.of(5, -1)) && jobs.size() == 1, "premature handoff");
                        jobs.remove().run();
                        f.show(result);
                        check(f.events.equals(List.of(5, -1, result.taskId)) && jobs.isEmpty(), "lost settled task");
                    }
                    var f = new Fixture();
                    f.show(original);
                    f.show(new Top(6, 11, "app", 0));
                    f.show(new Top(7, 11, "other", 0));
                    check(f.events.equals(List.of(5, 6, 7)) && jobs.isEmpty(), "foreign task not reported immediately");
                    f.show(original);
                    f.show(handler);
                    f.closed = true;
                    jobs.remove().run();
                    check(f.events.equals(List.of(5, 6, 7, 5, -1)), "retired observer published a task");
                }
                """);
    }

    @Test public void contentRequiresTheSameTopTaskProfileAndPackageAtDispatch() throws Exception {
        RuntimeSourceFixture.verify("""
                record Top(int taskId, int userId, String packageName, int immersive) {}
                static class HiddenTaskApi {
                    static Object getService() { return new Object(); }
                }
                static Top active;
                static Top top(Object service, int display, boolean includeInsets) {
                    check(display == 90 && !includeInsets, "queried wrong display or required window geometry");
                    return active;
                }
                """ + RuntimeSourceFixture.methods("WindowTaskObservation", "requireTop") + """
                public static void verify() throws Exception {
                    active = new Top(5, 10, "editor", -1);
                    requireTop(90, 5, 10, "editor");
                    for (Top replacement : List.of(new Top(6, 10, "editor", 0), new Top(5, 11, "editor", 0),
                            new Top(5, 10, "another", 1), new Top(-1, -1, "", -1))) {
                        active = replacement;
                        try {
                            requireTop(90, 5, 10, "editor");
                            throw new AssertionError("approved a different recipient: " + replacement);
                        } catch (IllegalStateException expected) {}
                    }
                }
                """);
    }

    @Test public void menuAndWindowPermissionsHaveIndependentLifetimes() throws Exception {
        RuntimeSourceFixture.verify("""
                record AndroidWindowTarget(Installation installation, Object task) {
                """ + RuntimeSourceFixture.nestedClass("AndroidWindowTarget", "Installation")
                        .replace("ComponentName", "String").replace("android.os.IBinder", "Object") + """
                }
                static class Context {}
                static class GraphicalPreferences {
                    static boolean enabled;
                    static boolean androidMenu(Context ignored) { return enabled; }
                }
                static class Session {
                    final Context context = new Context();
                    boolean closed, menuClaimed, publishMenu;
                    final java.util.Set<AndroidWindowTarget.Installation> permissions = new java.util.HashSet<>();
                """ + RuntimeSourceFixture.methods("AndroidWindowService", "claimMenu", "allowed", "remember") + """
                }
                public static void verify() {
                    var service = new Object();
                    var installation = new AndroidWindowTarget.Installation("app/main", 121, 34, service);
                    var target = new AndroidWindowTarget(installation, null);
                    var session = new Session();
                    check(session.claimMenu() == null, "list exposed by default");
                    GraphicalPreferences.enabled = true;
                    check(session.claimMenu() == null, "retrofitted permission to existing session");
                    session.publishMenu = true;
                    check(session.claimMenu() != null && session.claimMenu() == null, "expected one snapshot");
                    check(!session.allowed(target), "menu approved the window");
                    var transfer = new AndroidWindowTarget(installation, new Object());
                    session.remember(transfer);
                    check(!session.allowed(target), "task grant authorized new windows");
                    session.remember(target);
                    check(session.allowed(target) && !session.allowed(transfer), "borrowed a task silently");
                    for (var other : List.of(
                            new AndroidWindowTarget.Installation("app/other", 121, 34, service),
                            new AndroidWindowTarget.Installation("app/main", 122, 34, service),
                            new AndroidWindowTarget.Installation("app/main", 121, 35, service),
                            new AndroidWindowTarget.Installation("app/main", 121, 34, new Object()))) {
                        check(!session.allowed(new AndroidWindowTarget(other,null)), "inherited a grant");
                    }
                    session.closed = true;
                    check(!session.allowed(target) && !new Session().allowed(target), "grant outlived session");
                }
                """);
    }

    private static void verifyWindow(String scenario) throws Exception {
        RuntimeSourceFixture.verify("""
                static final class Handler {
                    final Queue<Runnable> queue = new ArrayDeque<>();
                    boolean defer;
                    void post(Runnable action) { if (defer) queue.add(action); else action.run(); }
                    void drain() { while (!queue.isEmpty()) queue.remove().run(); }
                }
                static class RemoteException extends Exception {}
                static class TaskRepository {
                    record TaskEntry(int taskId, int displayId, int userId, String packageName) {}
                }
                static class App {
                    final String packageName = "app";
                    final AppIdentity identity = new AppIdentity(12, packageName);
                    final Profile profile = new Profile();
                    static class Profile { boolean owns(int id) { return id == 10; } }
                }
                record AndroidWindowTarget(App app, TaskRepository.TaskEntry task) { void revalidate() {} }
                record AppIdentity(long profileSerialNumber, String packageName) {}
                static class BuildConfig { static String APPLICATION_ID = "host"; }
                static class PackageNameValidator { static boolean isSafe(String name) { return true; } }
                static class DesktopStateStore {
                    static final DesktopStateStore state = new DesktopStateStore();
                    final Map<AppIdentity, AppPresentationProfile> appPresentations = new HashMap<>();
                    static boolean writable = true;
                    static int reads;
                    static AppPresentationProfile presentation(AppIdentity app) {
                        reads++;
                        return state.appPresentations.get(app);
                    }
                    static Map<AppIdentity, AppPresentationProfile> presentations() { return state.appPresentations; }
                    static boolean update(java.util.function.Consumer<DesktopStateStore> change) {
                        if (writable) change.accept(state);
                        return writable;
                    }
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("VirtualDisplaySpec", "VirtualDisplaySpec")
                    + "static " + RuntimeSourceFixture.nestedClass("AppPresentationProfile", "AppPresentationProfile")
                    + "static " + RuntimeSourceFixture.nestedClass("AppPresentationProfileStore", "AppPresentationProfileStore") + """
                static class DesktopDisplayCatalog { static int require(int id, Object unique) { return id; } }
                interface IWindowDisplayObserver {
                    void changed(int taskId, int userId, String name, int immersive);
                    void failed(String reason);
                    void suspended();
                    abstract class Stub implements IWindowDisplayObserver {}
                }
                static class DisplayOperations {
                    static ApplicationDisplay last;
                    static ApplicationDisplay openWindow(VirtualDisplaySpec spec, AndroidWindowTarget grant, Runnable disconnected) {
                        return last = new ApplicationDisplay(disconnected, spec);
                    }
                }
                static class ApplicationDisplay {
                    int closed, views, resizes;
                    IWindowDisplayObserver observer;
                    final Runnable disconnect;
                    VirtualDisplaySpec actual;
                    ApplicationDisplay(Runnable disconnect, VirtualDisplaySpec spec) {
                        this.disconnect = disconnect;
                        actual = spec;
                    }
                    void prepareDrop(AndroidWindowDrag drag, Handler worker, Runnable start) { start.run(); }
                    boolean receiver(int task) { return task == 7; }
                    void start(AndroidWindowTarget target, IWindowDisplayObserver observer) { this.observer = observer; }
                    void resize(VirtualDisplaySpec spec) {
                        check(closed == 0, "resized a released display");
                        actual = spec;
                        resizes++;
                    }
                    IDisplayViewer viewer(int id) { views++; return new IDisplayViewer(); }
                    int id() { return 90; }
                    boolean contains(int display) { return display == id(); }
                    void close() { closed++; }
                }
                static class IDisplayViewer {
                    void attach(Object surface, Object token) throws RemoteException {}
                    void close() throws RemoteException {}
                }
                static class AndroidWindowFrames {
                    static int live;
                    AndroidWindowFrames(Handler h,int fd,int generation,VirtualDisplaySpec size,
                            java.util.function.Consumer<Throwable> fail) { live++; }
                    Object surface() { return this; }
                    void close() { live--; }
                    void release(int pool,int slot) {}
                }
                static class AndroidWindowInput {
                    static int keys, blurs;
                    AndroidWindowInput(IDisplayViewer v, VirtualDisplaySpec s) {}
                    void key(int scan, boolean down) { keys++; }
                    void blur() { blurs++; }
                    void releaseKeys() {}
                    void pointer(int a,int x,int y) {}
                    void scroll(int delta,int x,int y) {}
                }
                static class AndroidContentPayload {}
                static class AndroidWindowDrag {
                    void bind(AndroidWindowInput input) {}
                    void close() {}
                    void focused() {}
                    void response(int id, boolean accepted) {}
                    boolean holding() { return false; }
                    boolean permits(int action, boolean focused) { return focused; }
                }
                static class AndroidWindowContent {
                    final AndroidWindowDrag drag = new AndroidWindowDrag();
                    boolean allowed;
                    void clipboardChanged(AndroidContentPayload payload) { allowed = true; }
                    void cancelPaste() {}
                    void request(int format, int length, ApplicationDisplay display, int task, boolean paste) {
                        allowed = display != null && display == DisplayOperations.last && task == 5;
                    }
                    void cancel() { allowed = false; }
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("ApplicationWindow", "ApplicationWindow")
                        .replace("Consumer<", "java.util.function.Consumer<")
                    + "static " + RuntimeSourceFixture.nestedClass("AndroidWindow", "AndroidWindow")
                        .replace("Consumer<", "java.util.function.Consumer<")
                        .replace("ByteBuffer batch", "java.nio.ByteBuffer batch") + """
                static final List<Throwable> errors = new ArrayList<>();
                static int ready;
                static final List<Integer> modes = new ArrayList<>();
                static AndroidWindow start(int dpi) throws Exception {
                    var target = new AndroidWindowTarget(new App(), new TaskRepository.TaskEntry(5, 0, 10, "app"));
                    var window = new AndroidWindow(new Handler(), 7, target, errors::add, () -> ready++, modes::add,
                            new AndroidWindowContent());
                    window.output(0, true);
                    window.receive(10, 800, 600, dpi);
                    window.receive(12, 1, 0, 0);
                    return window;
                }
                static AndroidWindow start() throws Exception { return start(160); }
                """ + scenario);
    }

    @Test public void profileFollowsTheClientDensityWithoutResizingTheFramePool() throws Exception {
        verifyWindow("""
                public static void verify() throws Exception {
                    var app = new App().identity;
                    AppPresentationProfileStore.setScale(app, 80);
                    var window = start(262);
                    var display = DisplayOperations.last;
                    check(display.actual.densityDpi == 210, "ignored profile at launch");
                    display.observer.changed(5, 10, "app", 0);
                    var frames = window.frames;
                    var input = window.input;
                    int reads = DesktopStateStore.reads;
                    AppPresentationProfileStore.setScale(new AppIdentity(13, "app"), 150);
                    AppPresentationProfileStore.setScale(new AppIdentity(12, "other"), 120);
                    DesktopStateStore.writable = false;
                    check(!AppPresentationProfileStore.setScale(app, 130), "profile save should fail");
                    DesktopStateStore.writable = true;
                    check(display.resizes == 0 && DesktopStateStore.reads == reads, "unrelated profile refresh");
                    window.receive(10, 800, 600, 200);
                    check(display.actual.densityDpi == 160 && DesktopStateStore.reads == reads, "resized from stale DPI");
                    AppPresentationProfileStore.setScale(app, 125);
                    check(display.actual.densityDpi == 250 && window.link().densityDpi() == 250, "live scale");
                    AppPresentationProfileStore.setScale(app, 125);
                    check(display.resizes == 2, "redundant display resize");
                    AppPresentationProfileStore.reset(app);
                    check(display.actual.densityDpi == 200 && window.link().densityDpi() == 200, "wrong reset DPI");
                    check(window.frames == frames && window.input == input && window.generation == 1,
                            "DPI edit replaced pixel transport");
                    window.receive(13, 0, 0, 0);
                    window.receive(10, 900, 700, 640);
                    AppPresentationProfileStore.setScale(app, 200);
                    check(display.actual.densityDpi == 640, "exceeded private display limit");
                    window.receive(10, 900, 700, 480);
                    AppPresentationProfileStore.reset(app);
                    check(display.actual.densityDpi == 480, "lost latest base while clamped");
                    AppPresentationProfileStore.setScale(app, 50);
                    window.receive(10, 900, 700, 80);
                    check(display.actual.densityDpi == 80 && window.frames == null, "hidden window or minimum DPI");
                    try {
                        window.receive(10, 900, 700, 700);
                        throw new AssertionError("app profile accepted invalid client DPI");
                    } catch (IllegalArgumentException expected) {}
                    window.handler.defer = true;
                    AppPresentationProfileStore.setScale(app, 200);
                    check(window.handler.queue.size() == 1, "update not dispatched to window owner");
                    window.close();
                    AppPresentationProfileStore.reset(app);
                    check(window.handler.queue.size() == 1, "retained closed window");
                    window.handler.drain();
                    check(errors.isEmpty() && display.closed == 1, "late profile edit reached closed display");
                }
                """);
    }

    @Test public void onlyTheApprovedTaskCanResumeAfterAnIntermediateActivity() throws Exception {
        verifyWindow("""
                public static void verify() throws Exception {
                    var window = start();
                    var display = DisplayOperations.last;
                    var observer = display.observer;
                    observer.changed(5, 10, "app", 0);
                    observer.suspended();
                    window.output(0, true);
                    window.receive(13, 1, 0, 0);
                    window.receive(14, 30, 1, 0);
                    window.receive(17, 1, 4, 1);
                    check(!window.link().attached() && !window.link().focused() && !window.contentChannel.allowed,
                            "intermediate task acquired output or content");
                    check(AndroidWindowFrames.live == 0 && AndroidWindowInput.keys == 0, "input during handoff");
                    observer.changed(5, 10, "app", 0);
                    check(window.link().attached() && display.views == 2 && ready == 1, "original did not resume");
                    observer.suspended();
                    observer.changed(6, 10, "app", 0);
                    check(errors.size() == 1 && display.views == 2, "grant followed a different task");
                    window.close();
                    observer.suspended();
                    observer.changed(5, 10, "app", 0);
                    check(AndroidWindowFrames.live == 0 && display.closed == 1, "late handoff revived closed window");
                }
                """);
    }

    @Test public void outputIsBorrowedOnlyWhileVisibleAndOwnedByTheSelectedTask() throws Exception {
        verifyWindow("""
                public static void verify() throws Exception {
                    var window = start();
                    var original = DisplayOperations.last;
                    window.receive(21, 713, -2, 0);
                    check(window.link() == null, "unverified Android task published");
                    original.observer.changed(-1, -1, "", -1);
                    original.observer.changed(7, 10, "host", 1);
                    check(original.views == 0 && errors.isEmpty(), "attached before seeing selected app");
                    original.observer.changed(5, 10, "app", 1);
                    original.observer.changed(5, 10, "app", -1);
                    original.observer.changed(5, 10, "app", 1);
                    original.observer.changed(5, 10, "app", 0);
                    check(modes.equals(List.of(1, 0)), "lost or repeated immersive transition");
                    check(original.views == 1 && ready == 1 && AndroidWindowFrames.live == 1, "missing authorized output");
                    var link = window.link();
                    check(link.taskId() == 5 && link.displayId() == 90 && link.outputDisplayId() == 0
                            && link.focused() && link.attached() && link.reportedPid() == 713
                            && link.reportedWindow() == 4294967294L, "window identity or output confused");
                    check(window.hosts(new TaskRepository.TaskEntry(5,90,10,"app")), "own task not found");
                    check(!window.hosts(new TaskRepository.TaskEntry(5,0,10,"app")), "followed task to phone");
                    window.receive(17, 1, 4, 1);
                    check(window.contentChannel.allowed, "rejected drop on authorized window");
                    window.receive(14, 30, 1, 0);
                    window.output(0, false);
                    window.receive(17, 1, 4, 1);
                    check(!window.contentChannel.allowed, "unfocused host accepted drop");
                    window.receive(14, 31, 1, 0);
                    check(AndroidWindowInput.blurs == 1 && AndroidWindowInput.keys == 1, "input after focus loss");
                    window.output(-1, false);
                    window.receive(13, 0, 0, 0);
                    window.output(0, true);
                    check(original.closed == 0 && AndroidWindowFrames.live == 0 && original.views == 1, "hidden window retained output");
                    check(!window.link().attached() && !window.link().focused() && window.link().taskId() == 5,
                            "view detachment lost task identity");
                    window.receive(13, 1, 0, 0);
                    window.receive(10, 800, 600, 160);
                    window.receive(10, 801, 600, 240);
                    check(original.views == 2 && original.resizes == 1 && AndroidWindowFrames.live == 1, "resize recreated task");
                    check(window.link().densityDpi() == 240 && window.link().attached(), "stale geometry after resize");
                    window.receive(17, 1, 4, 1);
                    check(!window.contentChannel.allowed, "stale output accepted drop");
                    window.receive(12, 0, 0, 0);
                    window.receive(18, 1, 0, 3);
                    check(!window.contentChannel.allowed, "paste without keyboard focus");
                    window.clipboardChanged(new AndroidContentPayload());
                    check(!window.contentChannel.allowed, "unfocused clipboard leak");
                    window.receive(17, 1, 4, 3);
                    check(window.contentChannel.allowed, "drop required keyboard focus");
                    window.receive(12, 1, 0, 0);
                    var batch = java.nio.ByteBuffer.allocate(80);
                    batch.putInt(10).putInt(801).putInt(600).putInt(240);
                    batch.putInt(10).putInt(802).putInt(600).putInt(240);
                    batch.putInt(14).putInt(30).putInt(1).putInt(0);
                    batch.putInt(10).putInt(803).putInt(600).putInt(240);
                    batch.putInt(10).putInt(804);
                    window.receive(batch);
                    check(original.resizes == 3 && window.size.width == 803 && AndroidWindowInput.keys == 2
                            && batch.position() == 8, "lost input or replayed intermediate geometry");
                    window.receive(batch.putInt(640).putInt(160));
                    check(original.resizes == 4 && window.size.width == 804 && batch.position() == 0,
                            "fragmented configuration lost");
                    original.disconnect.run();
                    check(errors.size() == 1 && errors.remove(0) instanceof IOException, "lost service not reported");
                    window.close();
                    check(!window.contentChannel.allowed, "drop survived display release");
                    var replacement = start();
                    var current = DisplayOperations.last;
                    original.observer.changed(5, 10, "app", 1);
                    check(original.closed == 1 && current != original && current.views == 0, "stale service reused");
                    current.observer.changed(5, 11, "app", 1);
                    current.observer.changed(6, 10, "app", 1);
                    current.observer.changed(5, 10, "other", 1);
                    check(modes.size() == 2, "foreign or retired window changed fullscreen");
                    check(current.views == 0 && errors.size() == 3 && ready == 1, "wrong task received authorization");
                    replacement.close();
                    var leaves = start();
                    var observed = DisplayOperations.last.observer;
                    observed.changed(5, 10, "app", 0);
                    observed.changed(7, 10, "host", 0);
                    check(errors.size() == 4 && errors.get(3) == null, "receiver kept the app running");
                    leaves.close();
                    check(AndroidWindowFrames.live == 0, "frame pool leaked");
                }
                """);
    }
}
