package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Protocol-neutral session controls; native catalogs and lifetimes remain with their backends. */
final class GraphicalSessions {
    record Application(Session session, long window) { }
    record Identity(DesktopExecBackend backend, int executorUid, int serverUid) { }
    record Control(long serial, boolean requestedFullscreen, Boolean actualFullscreen,
            long maximizeSerial, io.github.mekhontsev.magicdesk.hosted.HostedMaximization requestedMaximization,
            io.github.mekhontsev.magicdesk.hosted.HostedMaximization actualMaximization,
            io.github.mekhontsev.magicdesk.hosted.HostedWindowInteraction interaction) { }
    record Window(long id, String title, boolean mapped, String appId, String role,
            io.github.mekhontsev.magicdesk.hosted.HostedWindowLayout layout, Control control) { }
    interface Session {
        String id();
        String name();
        GraphicalProtocol protocol();
        Identity identity();
        List<AndroidWindow.Link> androidWindows();
        default Map<String, Object> details() { return Map.of(); }
        default Map<String, Object> windowDetails(long window) { return Map.of(); }
        String state();
        String error();
        HostedApplicationLifetime lifetime();
        boolean ready();
        boolean stopped();
        boolean canExecute();
        GraphicalConnection connect(int uid, ExecutorSocketEndpoint.Factory factory, Runnable ended) throws java.io.IOException;
        List<HostedLaunchWindows.Window> launchWindows();
        List<Window> windows();
        List<HostedWindowPresentation.Observation> hosts();
        void closeWindow(long window, boolean force);
        void detachViewer(int taskId);
        void listen(Runnable listener);
        void unlisten(Runnable listener);
        default void execute(String command, String directory) { execute(command, directory, null); }
        void execute(String command, String directory, CommandExecution.Completion observer);
        void close();
        Intent windowIntent(Context context, long window);
        int hostTaskId(long window);
        void recordUse(long window, RecentLaunchScope scope);
        HostedWindowPresentation presentation();
        HostedContentTransfer transfer(Context context);
        HostedOffscreen offscreen();
        HostedSessionClose shutdown();
        default void requestClose() {
            if (!ready()) throw new IllegalStateException("Graphical session is not ready");
            shutdown().request(windows().stream().filter(window -> window.layout().parent() == 0)
                    .map(Window::id).toList(), window -> closeWindow(window, false));
            refresh();
        }
        default void cancelClose() { shutdown().cancel(); changed(id(), "close_cancelled"); }
        default void refresh() {
            if (shutdown().completed(ready(), !windows().isEmpty())) { close(); return; }
            refreshOffscreen();
        }
        default void setOffscreen(HostedOffscreen.Size size) {
            if (size != null && GraphicalShells.state(id()).displayId() >= 0)
                throw new IllegalStateException("Detach shell integration before enabling offscreen output");
            offscreen().configure(size);
            if (size != null) presentation().detachOutputs();
            refreshOffscreen();
            changed(id(), "output_changed");
        }
        default void refreshOffscreen() {
            var owner = offscreen();
            if (!owner.enabled() || !ready() || presentation().hasOutputs()) return;
            try {
                var size = owner.size();
                owner.reconcile(true, protocol() == GraphicalProtocol.X11 ? List.of(new HostedOffscreen.Target(0, size))
                        : windows().stream().filter(Window::mapped).map(window -> {
                            var layout = window.layout();
                            var fitted = layout.constraints().size(layout.parent() == 0 ? size.width() : layout.width(),
                                    layout.parent() == 0 ? size.height() : layout.height());
                            return new HostedOffscreen.Target(window.id(), new HostedOffscreen.Size(fitted.width(), fitted.height()));
                        }).toList());
            } catch (RuntimeException failure) { owner.failed(failure); }
        }
        default Application redirect() { return null; }
        default boolean desktop() { return false; }
        default boolean application() { return !desktop(); }
        default boolean canIntegrateShell() { return false; }
        default AutoCloseable bindShell(DesktopShellActivity host, java.util.function.Consumer<String> ended) {
            throw new UnsupportedOperationException("Shell integration is unavailable for this session");
        }
        default void watch(Activity activity) { }
        default void unwatch(Activity activity) { }
        String presentationKey();
        int scalePercent();
        void setScale(int percent);
    }

    static Application findRecipe(String key) {
        var x11 = X11Sessions.findRecipe(key);
        if (x11 != null) return new Application(new X11(x11.session()), x11.window());
        for (var session : WaylandSessions.list()) {
            long window = session.recipeWindow(key);
            if (window >= 0) return new Application(new Wayland(session), window);
        }
        return null;
    }
    static Session startApplication(Context context, DesktopLaunchRequest request, RecentApplicationStore.Entry recipe) {
        var exec = request.exec;
        return switch (exec.graphics.protocol()) {
            case X11 -> new X11(X11Sessions.startCommand(context, request.name, exec.command,
                    exec.workingDirectory, request.desktopFilePath, recipe, exec.backend, exec.graphics));
            case WAYLAND -> new Wayland(WaylandSessions.startApplication(context, request.name, exec.command,
                    exec.workingDirectory, exec.backend, exec.graphics, recipe));
        };
    }
    static Session start(Context context, GraphicalProtocol protocol, String name, String command, String directory,
            DesktopExecBackend backend, String keyboard, boolean desktop) {
        return start(context, protocol, name, command, directory, backend, keyboard, desktop, GraphicalConnectionMode.AUTO);
    }
    static Session start(Context context, GraphicalProtocol protocol, String name, String command, String directory,
            DesktopExecBackend backend, String keyboard, boolean desktop, GraphicalConnectionMode connection) {
        new GraphicalLaunchOptions(protocol, desktop, keyboard, "", "", connection);
        RuntimeCapabilities.current(context).require(context, backend.service());
        return switch (protocol) {
            case X11 -> {
                String cwd = DesktopExecWorkingDirectory.normalize(directory);
                String script = command == null || command.isBlank() ? "true" : command;
                if (!cwd.isEmpty()) script = "cd -- " + ShellCommandLine.quote(cwd) + " || exit\n" + script;
                yield new X11(X11Sessions.start(context, name, script, backend, keyboard, connection));
            }
            case WAYLAND -> new Wayland(WaylandSessions.start(context, name, command, directory, backend,
                    new GraphicalLaunchOptions(protocol, desktop, keyboard, "", "", connection), null));
        };
    }
    static Session find(String id) {
        var x11 = X11Sessions.find(id);
        if (x11 != null) return new X11(x11);
        var wayland = WaylandSessions.find(id);
        return wayland == null ? null : new Wayland(wayland);
    }
    static List<Session> list() {
        List<Session> result = new ArrayList<>();
        for (var session : X11Sessions.list()) result.add(new X11(session));
        for (var session : WaylandSessions.list()) result.add(new Wayland(session));
        return List.copyOf(result);
    }
    static int count() { return X11Sessions.count() + WaylandSessions.count(); }
    private static final java.util.concurrent.CopyOnWriteArrayList<Runnable> LISTENERS = new java.util.concurrent.CopyOnWriteArrayList<>();
    static void listen(Runnable listener) { LISTENERS.addIfAbsent(listener); }
    static void unlisten(Runnable listener) { LISTENERS.remove(listener); }
    static void changed(String sessionId, String operation) {
        try {
            DesktopAutomationEventJournal.record("graphics", operation, true, "", new org.json.JSONObject().put("sessionId", sessionId));
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
        finally { ResourceCleanup.all(LISTENERS, Runnable::run, null); }
    }
    static void closeAll() { ResourceCleanup.run(X11Sessions::closeAll, WaylandSessions::closeAll); }
    static void prepareForExit() { ResourceCleanup.run(X11Sessions::prepareForExit, WaylandSessions::prepareForExit); }

    private static final class X11 implements Session {
        final X11Sessions.Session session;
        final Map<Runnable, X11Sessions.Listener> listeners = new LinkedHashMap<>();
        X11(X11Sessions.Session session) { this.session = session; }
        public String id() { return session.id(); }
        public String name() { return session.name; }
        public GraphicalProtocol protocol() { return GraphicalProtocol.X11; }
        public Identity identity() { return new Identity(session.execution.commands.backend, session.execution.commands.uid, session.execution.serverUid); }
        public List<AndroidWindow.Link> androidWindows() { return session.execution.androidWindows(); }
        public Map<String, Object> details() {
            return Map.of("display", session.display(), "dpi", session.dpi(),
                    "application", session.application, "fileEnvironment", session.fileEnvironment());
        }
        public Map<String, Object> windowDetails(long id) {
            for (var window : session.windows()) if (window.id() == id) return Map.of("instance", window.instance(),
                    "className", window.className(), "hostManaged", window.management().managed());
            return Map.of();
        }
        public String state() { return session.state().name(); }
        public String error() { return session.error(); }
        public HostedApplicationLifetime lifetime() { return session.applicationLifetime; }
        public boolean ready() { return session.ready(); }
        public boolean stopped() { return session.stopped(); }
        public boolean canExecute() { return session.canExecuteHostCommand(); }
        public GraphicalConnection connect(int uid, ExecutorSocketEndpoint.Factory factory, Runnable ended) throws java.io.IOException {
            return session.connect(uid, factory, ended);
        }
        public boolean desktop() { return true; }
        public boolean application() { return session.application; }
        public boolean canIntegrateShell() { return !session.application; }
        public AutoCloseable bindShell(DesktopShellActivity host, java.util.function.Consumer<String> ended) {
            var binding = session.bindShell(host.panels().shellScope(), host.getCurrentDisplayId(),
                    host.getResources().getDisplayMetrics().densityDpi, ended);
            binding.origin(id());
            try {
                binding.host(host.shellSurfaceHost(surface -> new X11SurfaceOutput(binding.openOutput(surface.id()))),
                        host.shellPresentation());
                return binding;
            } catch (RuntimeException error) { binding.close(); throw error; }
        }
        public String presentationKey() { return session.presentationKey; }
        public int scalePercent() { return session.scalePercent(); }
        public void setScale(int percent) { session.setScale(percent); }
        public List<HostedLaunchWindows.Window> launchWindows() {
            return session.windows().stream().map(window -> new HostedLaunchWindows.Window(
                    window.id(), window.mapped(), X11Sessions.role(window))).toList();
        }
        public List<Window> windows() {
            return session.windows().stream().map(window -> {
                var control = window.management();
                return new Window(window.id(), window.title(), window.mapped(), window.className(),
                        X11Sessions.role(window).name().toLowerCase(java.util.Locale.ROOT), window.layout(),
                        new Control(Integer.toUnsignedLong(control.request().serial()), control.request().fullscreen(), control.actual().fullscreen(),
                                Integer.toUnsignedLong(control.maximization().serial()), control.maximization().requested(), control.maximization().actual(),
                                control.interaction()));
            }).toList();
        }
        public List<HostedWindowPresentation.Observation> hosts() { return session.presentation.observations(); }
        public void closeWindow(long window, boolean force) { session.closeWindow(window, force); }
        public void detachViewer(int taskId) { session.presentation.detachViewer(taskId); }
        public void listen(Runnable listener) {
            if (listeners.containsKey(listener)) return;
            X11Sessions.Listener adapter = listener::run;
            listeners.put(listener, adapter); session.listen(adapter);
        }
        public void unlisten(Runnable listener) { var adapter = listeners.remove(listener); if (adapter != null) session.unlisten(adapter); }
        public void execute(String command, String directory, CommandExecution.Completion observer) {
            String cwd = DesktopExecWorkingDirectory.normalize(directory);
            session.execute(cwd.isEmpty() ? command : "cd -- " + ShellCommandLine.quote(cwd) + " || exit\n" + command, observer);
        }
        public void close() { session.close(); }
        public Intent windowIntent(Context context, long window) { session.claimWindow(window); return X11Activity.windowIntent(context, session, window); }
        public int hostTaskId(long window) { return session.hostTaskId(window); }
        public void recordUse(long window, RecentLaunchScope scope) { session.recordUse(window, scope); }
        public HostedWindowPresentation presentation() { return session.presentation; }
        public HostedContentTransfer transfer(Context context) { return X11ContentExchange.transfer(context, session); }
        public HostedOffscreen offscreen() { return session.offscreen; }
        public HostedSessionClose shutdown() { return session.shutdown; }
        public Application redirect() {
            var target = session.redirect();
            return target == null ? null : new Application(new X11(target.session()), target.window());
        }
    }
    private static final class Wayland implements Session {
        final WaylandSessions.Session session;
        final Map<Runnable, WaylandSessions.Listener> listeners = new LinkedHashMap<>();
        Wayland(WaylandSessions.Session session) { this.session = session; }
        public String presentationKey() { return session.presentationKey; }
        public int scalePercent() { return session.scalePercent(); }
        public void setScale(int percent) { session.setScale(percent); }
        public String id() { return session.id(); }
        public HostedOffscreen offscreen() { return session.offscreen; }
        public HostedSessionClose shutdown() { return session.shutdown; }
        public String name() { return session.name; }
        public GraphicalProtocol protocol() { return GraphicalProtocol.WAYLAND; }
        public Identity identity() { return new Identity(session.execution.commands.backend, session.execution.commands.uid, session.execution.serverUid); }
        public List<AndroidWindow.Link> androidWindows() { return session.execution.androidWindows(); }
        public String state() { return session.state(); }
        public String error() { return session.error(); }
        public HostedApplicationLifetime lifetime() { return session.applicationLifetime; }
        public boolean ready() { return session.ready(); }
        public boolean stopped() { return session.stopped(); }
        public boolean canExecute() { return session.execution.canExecuteHostCommand(); }
        public GraphicalConnection connect(int uid, ExecutorSocketEndpoint.Factory factory, Runnable ended) throws java.io.IOException {
            return session.connect(uid, factory, ended);
        }
        public boolean desktop() { return session.desktop; }
        public boolean canIntegrateShell() { return session.canIntegrateShell(); }
        public AutoCloseable bindShell(DesktopShellActivity host, java.util.function.Consumer<String> ended) {
            var binding = session.bindShell(host.panels().shellScope(), host.getCurrentDisplayId(),
                    host.getResources().getDisplayMetrics().densityDpi,
                    new WaylandShellBinding.Listener() {
                        public void changed() { }
                        public void closed(String reason) { ended.accept(reason); }
                    });
            try {
                binding.host(host.shellSurfaceHost(surface -> session.surfaceOutput(
                        binding.openOutput(surface.id(), surface.bounds().width(), surface.bounds().height()))),
                        host.shellPresentation());
                binding.origin(id());
                binding.tasks(host.shellTasks());
                return binding;
            } catch (RuntimeException error) { binding.close(); throw error; }
        }
        public List<HostedLaunchWindows.Window> launchWindows() {
            return session.windows().stream().map(window -> new HostedLaunchWindows.Window(
                    window.id(), window.mapped(), WaylandSessions.role(window))).toList();
        }
        public List<Window> windows() {
            return session.windows().stream().map(window -> new Window(window.id(), window.title(), window.mapped(),
                    window.appId(), WaylandSessions.role(window).name().toLowerCase(java.util.Locale.ROOT), WaylandSessions.layout(window), new Control(window.requestSerial(), window.fullscreen(), null,
                            window.maximizeSerial(), window.maximized() ? io.github.mekhontsev.magicdesk.hosted.HostedMaximization.BOTH
                            : io.github.mekhontsev.magicdesk.hosted.HostedMaximization.NONE, null, window.interaction()))).toList();
        }
        public List<HostedWindowPresentation.Observation> hosts() { return session.presentation.observations(); }
        public void closeWindow(long window, boolean force) { session.closeWindow(window, force); }
        public void detachViewer(int taskId) { session.presentation.detachViewer(taskId); }
        public void listen(Runnable listener) {
            if (listeners.containsKey(listener)) return;
            WaylandSessions.Listener adapter = listener::run;
            listeners.put(listener, adapter); session.listen(adapter);
        }
        public void unlisten(Runnable listener) { var adapter = listeners.remove(listener); if (adapter != null) session.unlisten(adapter); }
        public void watch(Activity activity) { session.presentation.host(activity); }
        public void unwatch(Activity activity) { session.presentation.hostRemoved(activity, 0, false); }
        public void execute(String command, String directory, CommandExecution.Completion observer) {
            session.execute(command, directory, observer);
        }
        public void close() { session.close(); }
        public int hostTaskId(long window) { return session.hostTaskId(window); }
        public void recordUse(long window, RecentLaunchScope scope) { session.recordUse(scope); }
        public HostedWindowPresentation presentation() { return session.presentation; }
        public HostedContentTransfer transfer(Context context) { return WaylandContentExchange.transfer(context, session); }
        public Intent windowIntent(Context context, long window) {
            if (window != 0 && !session.containsWindow(window)) throw new IllegalArgumentException("Select a live Wayland toplevel");
            session.presentation.claim(window);
            return session.windowIntent(context, window);
        }
    }

    static void openWindow(Activity source, Session session, long window, BuiltInWindowLauncher.Callback done) {
        int display = ToolApplications.targetFor(source).displayId;
        if (!showViewer(source, session, window, display, null, null, done))
            ToolApplications.openSibling(source, session.windowIntent(source, window), done);
    }

    static void openWindow(Context context, Session session, long window, ToolLaunchTarget target,
            String uniqueId, BuiltInWindowLauncher.Callback done) {
        if (!showViewer(context, session, window, target.displayId, target, uniqueId, done))
            ToolApplications.open(context, session.windowIntent(context, window), target, uniqueId, done);
    }

    private static boolean showViewer(Context context, Session session, long window, int display,
            ToolLaunchTarget target, String uniqueId, BuiltInWindowLauncher.Callback done) {
        if (!session.desktop()) return false;
        int taskId = session.presentation().viewerTask(display, window);
        if (taskId < 0) return false;
        var frame = BuiltInWindowRegistry.composedFrame(taskId);
        if (frame != null) {
            frame.present(target == null ? frame.target() : target, uniqueId, DesktopLaunchPresentation.automatic(),
                    result -> BuiltInWindowLauncher.complete(context, done, result.succeeded() ? null : result.asException()));
            return true;
        }
        if (target == null) {
            var local = InteractiveActivityLaunch.showOwnTask(context, taskId, display, DesktopLaunchPresentation.automatic());
            if (local == InteractiveActivityLaunch.OwnTaskResult.MISSING) return false;
            if (local == InteractiveActivityLaunch.OwnTaskResult.SHOWN) {
                done.onComplete(null);
                return true;
            }
        }
        // A live viewer owns this output. A failed raise must not open a second consumer.
        TaskCommandQueue.execute(() -> {
            try {
                if (target != null) target.requireCurrent(DesktopRuntimeBridge::hasWorkspace);
                InteractiveActivityLaunch.requireDestination(context, display, uniqueId);
                var live = TaskRepository.findLiveTask(display, taskId);
                if (live == null || live.displayId != display || !context.getPackageName().equals(live.packageName)
                        || !TaskRepository.isTransferable(live)) throw new IOException("Viewer has closed or moved");
                ApplicationTaskPlacement.showLive(live, target, uniqueId, result ->
                        BuiltInWindowLauncher.complete(context, done, result.success ? null : new IOException(result.message)));
            } catch (IOException | RuntimeException error) { BuiltInWindowLauncher.complete(context, done, error); }
        });
        return true;
    }

    private GraphicalSessions() { }
}
