package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class X11HostBindingTest {
    @Test public void borrowedResourcesAndWindowIntentRetainTheirLifetimes() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", "static " + RuntimeSourceFixture.nestedClass("X11HostBinding", "X11HostBinding") + """
            static final List<String> events = new ArrayList<>();
            static class HostedStartupWindow { static boolean temporary(Activity activity) { return false; } }
            static class Configuration { int densityDpi = 320; }
            static class Resources {
                final Configuration configuration = new Configuration();
                Configuration getConfiguration() { return configuration; }
            }
            static class HostedViewerActivity extends Activity {
                HostedViewerActivity(int task) { super(task); }
                record Area(float automatic) {}
                static Area displayArea(Activity activity) { return new Area(1.3f); }
            }
            static class Activity {
                final int task;
                boolean focused = true;
                final Resources resources = new Resources();
                Activity(int task) { this.task = task; }
                int getTaskId() { return task; }
                boolean hasWindowFocus() { return focused; }
                Resources getResources() { return resources; }
                boolean isDestroyed() { return false; }
                boolean isFinishing() { return false; }
                Display getDisplay() { return new Display(); }
            }
            static class Display { int getDisplayId() { return 7; } }
            record X11WindowManagement(boolean managed, Request request, State actual) {
                Object interaction() { return null; }
                record Request(int serial, boolean fullscreen) { }
                record State(boolean fullscreen) { }
                io.github.mekhontsev.magicdesk.x11.X11WindowManagement.Maximization maximization() {
                    return new io.github.mekhontsev.magicdesk.x11.X11WindowManagement.Maximization(request.serial(),
                            io.github.mekhontsev.magicdesk.hosted.HostedMaximization.NONE, io.github.mekhontsev.magicdesk.hosted.HostedMaximization.NONE);
                }
            }
            static class X11Session {
                record Window(long id, X11WindowManagement management) {
                    io.github.mekhontsev.magicdesk.hosted.HostedWindowLayout layout() { return io.github.mekhontsev.magicdesk.hosted.HostedWindowLayout.NONE; }
                }
                record Cursor(Object image, int hotspotX, int hotspotY, boolean hidden) { }
                static class Output {
                    boolean closed;
                    Output borrowDependents(java.util.function.Consumer<io.github.mekhontsev.magicdesk.x11.X11FamilyGeometry> changed) { return new Output(); }
                    void focus() { }
                    void blurFamily() { }
                    void close() { if (!closed) { closed = true; events.add("output"); } }
                }
            }
            static class X11Sessions {
                interface Listener {
                    void onChanged();
                    default void onFrame(X11Session.Output output, int width, int height, boolean available) { }
                    default void onCursor(X11Session.Output output, X11Session.Cursor cursor) { }
                    default void onWindowGesture(long window, io.github.mekhontsev.magicdesk.hosted.HostedWindowGesture gesture) { }
                }
                static class Session {
                    final Execution execution = new Execution();
                    static class Execution {
                        final Object gamepads = new Object();
                        Object gamepads() { return gamepads; }
                    }
                    final Presentation presentation = new Presentation();
                    class Presentation {
                        boolean hasFocusedHost() { return true; }
                        int recoveries;
                        void updateClient(Activity a,long window,boolean focused){host(a.getTaskId(),window,focused);}
                        boolean ownsHost(Activity a){return hosts.contains(a.getTaskId());}
                        void hostRemoved(Activity activity, long window, boolean requested) {
                            releaseHost(activity.getTaskId());
                            if (requested) recoveries++;
                        }
                    }
                    final List<Listener> listeners = new ArrayList<>();
                    final Set<Object> densities = new HashSet<>();
                    final Set<Integer> hosts = new HashSet<>();
                    final Map<Long, Object> owners = new HashMap<>();
                    List<X11Session.Window> windows = List.of();
                    X11Session.Output output;
                    X11WindowManagement.Request confirmed;
                    X11WindowManagement.State actual;
                    int opens, clientCloses, serverCloses, confirmations;
                    boolean lastForce;
                    void listen(Listener value) { listeners.add(value); }
                    void unlisten(Listener value) { listeners.remove(value); events.add("unlisten"); }
                    void host(int task, long window, boolean focused) { hosts.add(task); }
                    void releaseHost(int task) { hosts.remove(task); events.add("host"); }
                    void hostDensity(Object host, double scale, int display, boolean focused) {
                        check(Math.abs(scale - 1.3) < 0.00001, "host density lost fractional scale");
                        densities.add(host);
                    }
                    void releaseDensity(Object host) { densities.remove(host); events.add("density"); }
                    X11Session.Output openOutput(long id) { opens++; return output = new X11Session.Output(); }
                    List<X11Session.Window> windows() { return windows; }
                    boolean claimWindowControl(long id, Object host) { return owners.computeIfAbsent(id, key -> host) == host; }
                    void releaseWindowControl(Object host) { owners.values().removeIf(value -> value == host); events.add("owner"); }
                    void confirmMaximized(long id, Object host, long serial, io.github.mekhontsev.magicdesk.hosted.HostedMaximization actual) {
                        check(owners.get(id) == host, "only owner confirms maximization");
                    }
                    void confirmInteraction(long id,Object host,Object state) { check(owners.get(id)==host,"interaction owner"); }
                    void confirmFullscreen(long id, Object host, X11WindowManagement.Request request, X11WindowManagement.State state) {
                        check(owners.get(id) == host, "only the owner may confirm");
                        confirmed = request; actual = state; confirmations++;
                    }
                    void closeWindow(long id, boolean force) { clientCloses++; lastForce = force; events.add("client"); }
                    void close() { serverCloses++; events.add("server"); }
                    void window(int serial, boolean requested, boolean actual) {
                        windows = List.of(new X11Session.Window(31, new X11WindowManagement(true,
                                new X11WindowManagement.Request(serial, requested), new X11WindowManagement.State(actual))));
                    }
                }
            }
            interface HostedShellOutput { }
            record X11SurfaceOutput(X11Session.Output output) implements HostedShellOutput { }
            static class HostedFamilyWindows {
                interface Backend {
                    HostedShellOutput borrow(java.util.function.Consumer<HostedFamilyGeometry> changed, java.util.function.Consumer<Throwable> failed);
                    void mounted(HostedSurfaceView view);
                    void unmounted();
                    void released();
                    void focus(boolean focused, boolean dependent);
                }
                HostedFamilyWindows(Activity activity, HostedSurfaceView surface, Backend backend) { }
                void refresh() { }
                void focusChanged() { }
                boolean focused() { return false; }
                void cursor(Object image, int x, int y, boolean hidden) { }
                void close() { }
            }
            static class HostedSurfaceView {
                record Geometry(int width, int height) { }
                Geometry geometry() { return new Geometry(width, height); }
                X11SurfaceOutput output;
                Object gamepads;
                void gamepads(Object value) { gamepads = value; }
                boolean failBind;
                int width, height, cursors;
                void bind(X11SurfaceOutput output) { this.output = output; if (failBind) throw new IllegalStateException("bind failed"); }
                void release() { if (output != null) output.output().close(); output = null; }
                void requestFocus() { }
                void frame(int width, int height) { this.width = width; this.height = height; }
                void cursor(Object image, int hotspotX, int hotspotY, boolean hidden) { cursors++; }
            }
            record X11ContentExchange(Activity activity, X11Sessions.Session session, X11Session.Output output) { }
            static class HostedContentExchange {
                static boolean failClose;
                HostedContentExchange(Activity activity, HostedSurfaceView surface, X11ContentExchange backend) { }
                void focus(boolean focused) { }
                void close() { events.add("exchange"); if (failClose) throw new IllegalStateException("exchange"); }
            }
            static class BuiltInWindowRegistry { record ImmersiveRequest(boolean requested) { } }
            static class HostedWindowCommands {
                HostedWindowCommands(Activity activity, HostedSurfaceView surface,
                        java.util.function.BiConsumer<Long,io.github.mekhontsev.magicdesk.hosted.HostedMaximization> completed) { }
                void update(long serial, io.github.mekhontsev.magicdesk.hosted.HostedMaximization requested,
                        io.github.mekhontsev.magicdesk.hosted.HostedWindowConstraints constraints, float scale) { }
                void focusChanged() { } void observe() { } void close() { }
                void begin(io.github.mekhontsev.magicdesk.hosted.HostedWindowGesture gesture) { }
            }
            static class HostedTaskRequests {
                HostedTaskRequests(Activity activity, java.util.function.BooleanSupplier focused,java.util.function.Consumer<Object> done) { }
                void update(Object request) { } void observe() { } void close() { } void visible(boolean value) { }
                boolean attention() { return false; }
            }
            static class HostedFullscreen {
                static final List<HostedFullscreen> created = new ArrayList<>();
                final java.util.function.Consumer<Boolean> completed;
                boolean requested, closed;
                int requests;
                HostedFullscreen(Activity activity, HostedSurfaceView surface, java.util.function.Consumer<Boolean> completed) {
                    this.completed = completed; created.add(this);
                }
                void request(boolean requested) { this.requested = requested; requests++; completed.accept(requested); }
                void changed() { }
                void reject() { requested = false; completed.accept(false); }
                BuiltInWindowRegistry.ImmersiveRequest snapshot() { return new BuiltInWindowRegistry.ImmersiveRequest(requested); }
                void close() { closed = true; events.add("fullscreen"); }
            }
            public static void verify() {
                var session = new X11Sessions.Session(); session.window(-1, true, false);
                var activity = new HostedViewerActivity(10); var surface = new HostedSurfaceView();
                int[] changes = {0};
                var host = new X11HostBinding(activity, surface, session, 31, true, () -> changes[0]++);
                check(session.listeners.size() == 1 && session.densities.contains(host) && session.hosts.contains(10), "host registration");
                host.refresh(31, true);
                check(surface.gamepads == session.execution.gamepads(), "host must borrow its executor gamepad route");
                var output = session.output;
                check(session.opens == 1 && session.confirmed.serial() == -1 && session.actual.fullscreen(), "request identity and acknowledgement");
                var fullscreen = HostedFullscreen.created.get(0);
                host.refresh(31, true);
                check(fullscreen.requests == 1 && session.opens == 1, "same snapshot does not reopen or repeat request");
                session.window(2, false, true); host.refresh(31, true);
                check(fullscreen.requests == 2 && session.confirmed.serial() == 2 && !session.actual.fullscreen(), "new request replaces prior serial");
                host.onFrame(new X11Session.Output(), 12, 34, true);
                check(surface.width == 0, "foreign frame ignored");
                host.onFrame(output, 12, 34, true);
                check(surface.width == 12 && surface.height == 34, "own frame accepted");
                var cursor = new X11Session.Cursor(null, 0, 0, true);
                host.onCursor(new X11Session.Output(), cursor);
                check(surface.cursors == 0, "foreign cursor ignored");
                host.onCursor(output, cursor);
                check(surface.cursors == 1, "own cursor accepted");
                host.onFrame(output, 12, 34, false);
                check(surface.width == 0 && surface.height == 0, "unavailable frame clears geometry");

                var other = new X11HostBinding(new HostedViewerActivity(20), new HostedSurfaceView(), session, 31, false, () -> {});
                other.refresh(31, true);
                check(other.immersiveRequest() == null && HostedFullscreen.created.size() == 1, "only one fullscreen responder per window");
                events.clear(); host.close(false);
                check(events.equals(List.of("fullscreen", "owner", "exchange", "unlisten", "density", "output", "host")), "recreation release order: " + events);
                check(output.closed && fullscreen.closed && session.clientCloses == 0 && session.serverCloses == 0, "recreation retains client and server");
                check(!session.densities.contains(host) && session.densities.contains(other), "other host retains density registration");
                int eventCount = events.size(); host.close(true); host.onChanged(); host.onFrame(output, 20, 40, true);
                host.refresh(31, true); host.focusChanged(true); host.updateDensity(); host.presentationChanged(); host.rejectImmersive();
                check(events.size() == eventCount && changes[0] == 0 && surface.width == 0, "closed binding ignores late callbacks");
                host.onCursor(output, cursor);
                check(surface.cursors == 1, "closed binding ignores cursor");
                other.refresh(31, true);
                check(other.immersiveRequest() != null && HostedFullscreen.created.size() == 2, "remaining host acquires released fullscreen lease");
                check(other.requestClose(false), "live client defers Android removal");
                check(!session.output.closed && session.listeners.contains(other) && session.hosts.contains(20),
                        "save dialog retains the output, callbacks and Android host");
                check(session.clientCloses == 1 && !session.lastForce, "ordinary close uses graceful protocol");
                check(other.requestClose(false) && session.clientCloses == 2, "cancel allows a later close request");
                check(other.requestClose(true) && session.clientCloses == 3 && session.lastForce,
                        "force bypasses client confirmation without removing the host early");
                session.windows = List.of();
                events.clear(); other.close(true);
                check(events.equals(List.of("fullscreen", "owner", "exchange", "unlisten", "density", "output", "host")), "client close order: " + events);
                check(session.clientCloses == 3 && session.listeners.isEmpty() && session.densities.isEmpty() && session.hosts.isEmpty(), "individual host releases all leases without duplicate close");

                var desktopSession = new X11Sessions.Session();
                var desktop = new X11HostBinding(activity, new HostedSurfaceView(), desktopSession, 0, false, () -> {});
                desktop.refresh(0, true); desktop.close(true);
                check(desktopSession.serverCloses == 0 && desktopSession.clientCloses == 0, "whole desktop viewer retains server");
                var pending = new X11HostBinding(activity, new HostedSurfaceView(), desktopSession, 0, true, () -> {});
                pending.close(true);
                check(desktopSession.serverCloses == 1, "cancelled application startup stops owned session");

                var forcedDesktop = new X11HostBinding(activity, new HostedSurfaceView(), desktopSession, 0, false, () -> {});
                check(!forcedDesktop.requestClose(true) && desktopSession.serverCloses == 2, "explicit force stops whole session");
                forcedDesktop.close(false);

                var removedSession = new X11Sessions.Session(); removedSession.window(1, false, false);
                var removed = new X11HostBinding(activity, new HostedSurfaceView(), removedSession, 31, true, () -> {});
                removed.refresh(31, true); removedSession.windows = List.of(); removed.close(true);
                check(removedSession.clientCloses == 0, "already destroyed client is not closed again");

                var startupSession = new X11Sessions.Session();
                var startupSurface = new HostedSurfaceView();
                var startup = new X11HostBinding(activity, startupSurface, startupSession, 11, true, () -> {});
                startup.refresh(11, true);
                var splashOutput = startupSession.output;
                startup.refresh(31, true);
                check(splashOutput.closed && startupSession.opens == 2, "handoff replaces borrowed output");
                check(startupSession.clientCloses == 0 && startupSession.serverCloses == 0, "handoff does not close clients or server");
                startup.onFrame(splashOutput, 100, 100, true);
                check(startupSurface.width == 0, "late splash frames cannot update the new output");
                startup.onCursor(splashOutput, cursor);
                check(startupSurface.cursors == 0, "late splash cursor cannot update replacement");
                startup.close(false);

                var failedSurface = new HostedSurfaceView(); failedSurface.failBind = true;
                var failing = new X11HostBinding(activity, failedSurface, desktopSession, 0, false, () -> {});
                try { failing.refresh(0, true); throw new AssertionError("expected failed bind"); }
                catch (IllegalStateException expected) { }
                check(desktopSession.output.closed && failedSurface.output == null, "failed bind releases borrowed output");
                failedSurface.failBind = false; failing.refresh(0, true);
                check(!desktopSession.output.closed, "normal refresh can bind after local failure");
                failing.refresh(0, false);
                check(desktopSession.output.closed, "not-ready session releases output");
                failing.close(false);
                check(desktopSession.listeners.isEmpty(), "failed and recovered binding unsubscribes");

                var lost = new X11Sessions.Session(); lost.window(1, false, false);
                var lostHost = new X11HostBinding(activity, new HostedSurfaceView(), lost, 31, false, () -> {});
                lostHost.refresh(31,true); HostedContentExchange.failClose = true;
                try { lostHost.close(false); throw new AssertionError("expected exchange failure"); }
                catch (IllegalStateException ex) { check("exchange".equals(ex.getMessage()), "wrong teardown failure"); }
                check(lost.output.closed && lost.listeners.isEmpty() && lost.hosts.isEmpty() && lost.owners.isEmpty()
                        && lost.densities.isEmpty() && lost.serverCloses == 0, "failed release stranded presentation");
            }
            """, "ResourceCleanup", java.nio.file.Path.of("../hosted-runtime/src/main/java/io/github/mekhontsev/magicdesk/hosted/HostedMaximization.java").toAbsolutePath().toString(),
            java.nio.file.Path.of("../hosted-runtime/src/main/java/io/github/mekhontsev/magicdesk/hosted/HostedWindowGesture.java").toAbsolutePath().toString(),
            java.nio.file.Path.of("../hosted-runtime/src/main/java/io/github/mekhontsev/magicdesk/hosted/HostedWindowLayout.java").toAbsolutePath().toString(),
            java.nio.file.Path.of("../hosted-runtime/src/main/java/io/github/mekhontsev/magicdesk/hosted/HostedWindowConstraints.java").toAbsolutePath().toString(),
            java.nio.file.Path.of("../hosted-runtime/src/main/java/io/github/mekhontsev/magicdesk/hosted/HostedResizeRules.java").toAbsolutePath().toString(),
            java.nio.file.Path.of("../hosted-runtime/src/main/java/io/github/mekhontsev/magicdesk/hosted/HostedWindowInteraction.java").toAbsolutePath().toString(),
            java.nio.file.Path.of("../x11-runtime/src/main/java/io/github/mekhontsev/magicdesk/x11/X11WindowManagement.java").toAbsolutePath().toString());
    }
}
