package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class AndroidWindowTest {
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

    @Test public void outputIsBorrowedOnlyWhileVisibleAndOwnedByTheSelectedTask() throws Exception {
        RuntimeSourceFixture.verify("""
                static final class Handler { void post(Runnable action) { action.run(); } }
                static class RemoteException extends Exception {}
                static class TaskRepository {
                    record TaskEntry(int taskId, int displayId, int userId, String packageName) {}
                }
                static class App {
                    final String packageName = "app";
                    final Profile profile = new Profile();
                    static class Profile { boolean owns(int id) { return id == 10; } }
                }
                record AndroidWindowTarget(App app, TaskRepository.TaskEntry task) { void revalidate() {} }
                record VirtualDisplaySpec(int width, int height, int densityDpi) {}
                static class DesktopDisplayCatalog { static int require(int id, Object unique) { return id; } }
                interface IWindowDisplayObserver {
                    void changed(int taskId, int userId, String name, int immersive);
                    void failed(String reason);
                    abstract class Stub implements IWindowDisplayObserver {}
                }
                static class DisplayOperations {
                    static ApplicationDisplay last;
                    static ApplicationDisplay openWindow(VirtualDisplaySpec spec, AndroidWindowTarget grant, Runnable disconnected) {
                        return last = new ApplicationDisplay(disconnected);
                    }
                }
                static class ApplicationDisplay {
                    int closed, views, resizes;
                    IWindowDisplayObserver observer;
                    final Runnable disconnect;
                    ApplicationDisplay(Runnable disconnect) { this.disconnect = disconnect; }
                    void start(AndroidWindowTarget target, IWindowDisplayObserver observer) { this.observer = observer; }
                    void resize(VirtualDisplaySpec spec) { resizes++; }
                    IDisplayViewer viewer(int id) { views++; return new IDisplayViewer(); }
                    boolean contains(int display) { return display == 90; }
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
                    void pointer(int a,int x,int y) {}
                    void scroll(int delta,int x,int y) {}
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("AndroidWindow", "AndroidWindow")
                        .replace("Consumer<", "java.util.function.Consumer<")
                        .replace("ByteBuffer batch", "java.nio.ByteBuffer batch") + """
                static final List<Throwable> errors = new ArrayList<>();
                static int ready;
                static final List<Integer> modes = new ArrayList<>();
                static AndroidWindow start() throws Exception {
                    var target = new AndroidWindowTarget(new App(), new TaskRepository.TaskEntry(5, 0, 10, "app"));
                    var window = new AndroidWindow(new Handler(), 7, target, errors::add, () -> ready++, modes::add);
                    window.output(0, true);
                    window.receive(10, 800, 600, 160);
                    window.receive(12, 1, 0, 0);
                    return window;
                }
                public static void verify() throws Exception {
                    var window = start();
                    var original = DisplayOperations.last;
                    original.observer.changed(-1, -1, "", -1);
                    check(original.views == 0 && errors.isEmpty(), "attached before seeing selected app");
                    original.observer.changed(5, 10, "app", 1);
                    original.observer.changed(5, 10, "app", -1);
                    original.observer.changed(5, 10, "app", 1);
                    original.observer.changed(5, 10, "app", 0);
                    check(modes.equals(List.of(1, 0)), "lost or repeated immersive transition");
                    check(original.views == 1 && ready == 1 && AndroidWindowFrames.live == 1, "missing authorized output");
                    check(window.hosts(new TaskRepository.TaskEntry(5,90,10,"app")), "own task not found");
                    check(!window.hosts(new TaskRepository.TaskEntry(5,0,10,"app")), "followed task to phone");
                    window.receive(14, 30, 1, 0);
                    window.output(0, false);
                    window.receive(14, 31, 1, 0);
                    check(AndroidWindowInput.blurs == 1 && AndroidWindowInput.keys == 1, "input after focus loss");
                    window.output(-1, false);
                    window.receive(13, 0, 0, 0);
                    window.output(0, true);
                    check(original.closed == 0 && AndroidWindowFrames.live == 0 && original.views == 1, "hidden window retained output");
                    window.receive(13, 1, 0, 0);
                    window.receive(10, 800, 600, 160);
                    window.receive(10, 800, 600, 240);
                    check(original.views == 2 && original.resizes == 1 && AndroidWindowFrames.live == 1, "density change recreated task");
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
                    check(AndroidWindowFrames.live == 0, "frame pool leaked");
                }
                """);
    }
}
