package io.github.mekhontsev.magicdesk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import io.github.mekhontsev.magicdesk.wayland.IWaylandServer;
import io.github.mekhontsev.magicdesk.wayland.WaylandClientLaunch;
import io.github.mekhontsev.magicdesk.wayland.WaylandServer;
import io.github.mekhontsev.magicdesk.wayland.WaylandSession;
import java.io.IOException;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** Retained compositors and commands; Android hosts borrow their outputs. */
final class WaylandSessions {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.ExecutorService WORK = Executors.newSingleThreadExecutor(
            runnable -> new Thread(runnable, "WaylandLifecycle"));
    private static final Map<String, Session> SESSIONS = new LinkedHashMap<>();

    interface Listener {
        void changed();
        default void frame(long output, int width, int height) { }
        default void geometryChanged(long window) { }
        default void textInputChanged(long output) { }
        default void windowGesture(long window, io.github.mekhontsev.magicdesk.hosted.HostedWindowGesture gesture) { }
        default void contentOffer(io.github.mekhontsev.magicdesk.wayland.WaylandDataExchange.Offer offer) { }
        default void dragEvent(long output, long offer, boolean finished, boolean accepted) { }
        default void cursor(long output, android.graphics.Bitmap image, int hotspotX, int hotspotY, boolean hidden) { }
    }

    static Session start(Context context, String name, String command, String directory,
            DesktopExecBackend backend, GraphicalLaunchOptions graphics, RecentApplicationStore.Entry recipe) {
        return start(context, name, command, directory, backend, graphics, recipe, false);
    }

    static Session startApplication(Context context, String name, String command, String directory,
            DesktopExecBackend backend, GraphicalLaunchOptions graphics, RecentApplicationStore.Entry recipe) {
        return start(context, name, command, directory, backend, graphics, recipe, true);
    }

    private static Session start(Context context, String name, String command, String directory,
            DesktopExecBackend backend, GraphicalLaunchOptions graphics, RecentApplicationStore.Entry recipe, boolean application) {
        if (name == null || name.isBlank() || name.length() > 128)
            throw new IllegalArgumentException("Session name must contain 1 to 128 characters");
        String cwd = DesktopExecWorkingDirectory.normalize(directory);
        Session session = new Session(context.getApplicationContext(), name.trim(), new WaylandExecution(context, backend, graphics.keyboardDirectory(),
                graphics.fileEnvironment(), graphics.desktop(), graphics.connectionMode()), recipe, graphics.desktop(), application);
        synchronized (SESSIONS) {
            SESSIONS.put(session.id(), session);
            if (!MAIN.post(() -> session.start(command, cwd))) {
                SESSIONS.remove(session.id(), session);
                throw new IllegalStateException("Wayland startup queue is unavailable");
            }
        }
        return session;
    }

    static Session find(String id) { synchronized (SESSIONS) { return SESSIONS.get(id); } }
    static List<Session> list() { synchronized (SESSIONS) { return List.copyOf(SESSIONS.values()); } }
    static int count() { synchronized (SESSIONS) { return SESSIONS.size(); } }
    static void closeAll() { ResourceCleanup.all(list(), Session::close, null); }
    static void prepareForExit() { ResourceCleanup.all(list(), session -> session.presentation.close(), null); }
    static void forgetLaunchSource(String termuxPackage, String path) {
        for (var session : list()) session.forgetRecipe(termuxPackage, path);
    }

    static final class Session implements HostedWindowPresentation.Session, WaylandSession.Listener {
        final String name;
        final WaylandExecution execution;
        final String presentationKey;
        private volatile int scalePercent;
        final HostedWindowPresentation presentation;
        private final LinuxAddressRequests addresses;
        private final LinuxNotifications notifications;
        private final LinuxTray tray;
        private final LinuxTray.Replies trayReplies = new LinuxTray.Replies() {
            @Override public void action(int peer, int id, int action) {
                var current = renderer;
                if (!stopped() && current != null) current.trayAction(peer, id, action);
            }
            @Override public void menuShown(int peer, int id) {
                var current = renderer;
                if (!stopped() && current != null) current.trayMenuShown(peer, id);
            }
            @Override public void menuEvent(int peer, int id, int entry) {
                var current = renderer;
                if (!stopped() && current != null) current.trayMenuEvent(peer, id, entry);
            }
        };
        private final LinuxNotifications.Replies notificationReplies = new LinuxNotifications.Replies() {
            @Override public void action(int peer, int id, String key) {
                var current = renderer;
                if (!stopped() && current != null) current.notificationAction(peer, id, key);
            }
            @Override public void closed(int peer, int id, int reason) {
                var current = renderer;
                if (!stopped() && current != null) current.notificationClosed(peer, id, reason);
            }
        };
        final HostedOffscreen offscreen = new HostedOffscreen(window -> surfaceOutput(openOutput(window, 1, 1)),
                () -> GraphicalSessions.changed(id(), "output_ready"));
        final HostedSessionClose shutdown = new HostedSessionClose();
        @Override public boolean backgroundOutput() { return offscreen.enabled(); }
        @Override public void viewerAttached() { offscreen.close(); }
        private final Context context;
        private final OperationResources resources = new OperationResources();
        private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
        private final Map<Integer, Long> hosts = new LinkedHashMap<>();
        private final HostedWindowOwners windowControlOwners = new HostedWindowOwners();
        private volatile WaylandSession renderer;
        private volatile String state = "STARTING", error = "";
        private IBinder serverIdentity;
        private boolean registered;
        private final Runnable timeout = () -> fail(new IOException("Wayland server startup deadline expired"));
        private String startupCommand, startupDirectory;
        private String socket;
        private volatile RecentApplicationStore.Entry recipe;
        private RecentLaunchScope recentScope;
        private final boolean application;
        final boolean desktop;
        private final HostedApplicationLifetime applicationLifetime = new HostedApplicationLifetime();
        private final Runnable applicationTimeout = () -> fail(new IOException("Wayland application did not open a window"));
        private final BroadcastReceiver admission = new BroadcastReceiver() {
            @Override public void onReceive(Context source, Intent intent) {
                if (stopped() || getSentFromUid() != execution.serverUid
                        || !id().equals(intent.getStringExtra("session"))) return;
                String token = intent.getStringExtra("token");
                if (token == null || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                        execution.token.getBytes(StandardCharsets.UTF_8))) return;
                try {
                    var extras = intent.getExtras();
                    IBinder binder = extras == null ? null : extras.getBinder("server");
                    if (binder == null) throw new SecurityException("Missing Wayland server Binder");
                    String phase = intent.getStringExtra("phase");
                    if ("attach".equals(phase)) {
                        if (serverIdentity != null) throw new SecurityException("Wayland server already attached");
                        serverIdentity = binder;
                        renderer = new WaylandSession(IWaylandServer.Stub.asInterface(binder), execution.serverUid,
                                execution.renderer, Session.this);
                    } else if ("ready".equals(phase)) {
                        if (!binder.equals(serverIdentity) || renderer == null || !state.equals("STARTING"))
                            throw new SecurityException("Unknown Wayland readiness announcement");
                        socket = intent.getStringExtra("display");
                        if (socket == null || !socket.matches("wayland-[0-9]+"))
                            throw new SecurityException("Invalid Wayland socket name");
                        GraphicalDiagnostics.record(context, GraphicalDiagnostics.Protocol.WAYLAND,
                                execution.renderer, intent.getStringExtra("rendererDescription"));
                        unregister();
                        if (execution.hasRoutedEndpoint()) startRoutedEndpoint();
                        else if (execution.needsBroker()) startBroker(intent.getStringExtra("memoryLabel"));
                        else clientEndpointReady(socket);
                    }
                } catch (android.os.RemoteException | RuntimeException failure) { fail(failure); }
            }
        };

        private void clientEndpointReady(String endpoint) {
            if (execution.commands.uid != 2000) { publishClientEndpoint(endpoint); return; }
            var resource = resources.reserve();
            var current = renderer;
            WORK.execute(() -> {
                try {
                    if (stopped()) { resource.close(); return; }
                    execution.appearance.admit(execution.commands, resources, current::acceptAppearance);
                    resource.attach(execution.guestFiles.admit(execution.commands.uid, current::acceptGuestFiles,
                            error -> MAIN.post(() -> fail(error))));
                    MAIN.post(() -> publishClientEndpoint(endpoint));
                } catch (IOException | RuntimeException error) { resource.close(); MAIN.post(() -> fail(error)); }
            });
        }

        private void publishClientEndpoint(String endpoint) {
            if (stopped()) return;
            socket = endpoint;
            state = "READY";
            if (!desktop) LinuxAppearance.follow(context, resources, value -> {
                var connection = renderer;
                if (!stopped() && connection != null) connection.setColorScheme(value);
            });
            MAIN.removeCallbacks(timeout);
            // EVENT_WAIT: first client map after an application launch; expiry fails the launch.
            if (application) MAIN.postDelayed(applicationTimeout, 60_000);
            if (startupCommand != null && !startupCommand.isBlank()) launchCommand(startupCommand, startupDirectory, true);
            changed();
        }

        private void startBroker(String memoryLabel) {
            var channel = resources.reserve();
            var process = resources.reserve();
            try {
                var broker = new io.github.mekhontsev.magicdesk.wayland.WaylandBroker();
                channel.attach(broker);
                broker.ready().whenComplete((endpoint, failure) -> MAIN.post(() -> {
                    if (stopped()) return;
                    if (failure != null) fail(failure); else clientEndpointReady(endpoint);
                }));
                broker.ended().whenComplete((unused, failure) -> MAIN.post(() -> {
                    if (!stopped()) fail(failure == null ? new IOException("Wayland broker ended") : failure);
                }));
                String upstream = socket;
                WORK.execute(() -> {
                    try {
                        if (stopped()) { process.close(); return; }
                        process.attach(execution.startBroker(broker, upstream, memoryLabel, (code, output, failure) -> {
                            process.close();
                            MAIN.post(() -> { if (!stopped()) fail(failure != null ? failure
                                    : new IOException("Wayland broker exited (" + code + "): " + output)); });
                        }));
                    } catch (RuntimeException failure) { process.close(); MAIN.post(() -> fail(failure)); }
                });
            } catch (IOException | RuntimeException failure) { channel.close(); process.close(); fail(failure); }
        }

        private void startRoutedEndpoint() {
            var resource = resources.reserve();
            var current = renderer;
            WORK.execute(() -> {
                try {
                    if (stopped()) { resource.close(); return; }
                    var endpoint = new ExecutorSocketEndpoint(execution.commands.uid, 0, execution.commands.endpointFactory(), current::acceptClient,
                            error -> MAIN.post(() -> fail(error)));
                    resource.attach(endpoint);
                    MAIN.post(() -> clientEndpointReady(endpoint.name));
                } catch (java.io.IOException | RuntimeException error) {
                    resource.close(); MAIN.post(() -> fail(error));
                }
            });
        }

        Session(Context context, String name, WaylandExecution execution, RecentApplicationStore.Entry recipe, boolean desktop, boolean application) {
            this.context = context; this.name = name; this.execution = execution;
            this.recipe = recipe; this.desktop = desktop; this.application = application && !desktop;
            presentationKey = GraphicalPresentationPreferences.key(execution.commands.scope,
                    recipe == null ? "" : recipe.sourcePath());
            scalePercent = GraphicalPresentationPreferences.load(context, presentationKey);
            presentation = new HostedWindowPresentation(context, this);

            notifications = new LinuxNotifications(context, execution.id, name, presentation, () -> this.recipe,
                    notificationReplies);
            tray = LinuxTray.of(context, execution.id, name, () -> this.recipe, trayReplies, this::trayChanged);
            addresses = new LinuxAddressRequests(context, name);
        }

        private void start(String command, String directory) {
            if (stopped()) return;
            startupCommand = command;
            startupDirectory = directory;
            try {
                MagicDeskRuntime.startTools(context, false);
                context.registerReceiver(admission, new IntentFilter(WaylandServer.ACTION), null, MAIN, Context.RECEIVER_EXPORTED);
                registered = true;
                // EVENT_WAIT: authenticated server readiness; expiry releases startup resources.
                MAIN.postDelayed(timeout, 60_000);
                var process = resources.reserve();
                WORK.execute(() -> {
                    try {
                        if (stopped()) { process.close(); return; }
                        process.attach(execution.startServer((code, output, failure) -> {
                            process.close();
                            if (!stopped()) fail(failure != null ? failure : new IOException("Wayland server exited (" + code + "): " + output));
                        }));
                    } catch (IOException | RuntimeException failure) { process.close(); fail(failure); }
                });
            } catch (RuntimeException failure) { fail(failure); }
        }

        String id() { return execution.id; }
        int scalePercent() { return scalePercent; }
        void setScale(int scale) {
            if (!AppPresentationProfile.isValidScale(scale)) throw new IllegalArgumentException("Invalid Linux scale");
            if (scalePercent == scale) return;
            scalePercent = scale;
            changed();
        }
        String state() { return state; }
        String error() { return error; }
        boolean stopped() { return state.equals("CLOSED") || state.equals("FAILED"); }
        @Override public boolean ready() { return state.equals("READY") && renderer != null && !renderer.isClosed(); }
        GraphicalConnection connect(int uid, ExecutorSocketEndpoint.Factory factory, Runnable ended) throws IOException {
            var current=renderer;
            if (!ready() || current==null) throw new IOException("Wayland session is not ready");
            var description=new android.os.Bundle(); description.putString("graphicsProtocol","wayland");
            return GraphicalConnection.acquire(resources,uid,factory,current::acceptClient,description,ended);
        }
        List<WaylandSession.Window> windows() { var current = renderer; return current == null ? List.of() : current.windows(); }
        java.util.concurrent.CompletableFuture<io.github.mekhontsev.magicdesk.wayland.WaylandWindowInspection> inspectWindow(long window, int limit) {
            if (!ready()) throw new IllegalStateException("Wayland session is not ready");
            return renderer.inspectWindow(window, limit);
        }
        @Override public boolean containsWindow(long id) { return windows().stream().anyMatch(window -> window.id() == id); }
        void listen(Listener listener) { listeners.add(listener); }
        void unlisten(Listener listener) { listeners.remove(listener); }
        private Listener clipboardOwner;
        void claimClipboard(Listener owner) {
            clipboardOwner = owner;
            if (ready()) renderer.content().active(true);
        }
        void releaseClipboard(Listener owner) {
            if (clipboardOwner != owner) return;
            clipboardOwner = null;
            if (ready()) renderer.content().active(false);
        }
        io.github.mekhontsev.magicdesk.wayland.WaylandDataExchange content() {
            if (!ready()) throw new IllegalStateException("Wayland session unavailable");
            return renderer.content();
        }
        io.github.mekhontsev.magicdesk.wayland.IWaylandServer contentFiles() {
            if (!ready()) throw new IllegalStateException("Wayland session unavailable");
            return renderer.contentFiles();
        }
        @Override public void contentOffer(io.github.mekhontsev.magicdesk.wayland.WaylandDataExchange.Offer offer) {
            if (stopped()) return;
            if (offer.channel() == io.github.mekhontsev.magicdesk.wayland.WaylandDataExchange.CLIPBOARD) {
                if (clipboardOwner != null) clipboardOwner.contentOffer(offer);
            } else for (var listener : listeners) listener.contentOffer(offer);
        }
        @Override public void dragEvent(long output, long offer, boolean finished, boolean accepted) {
            if (!stopped()) for (var listener : listeners) listener.dragEvent(output, offer, finished, accepted);
        }
        @Override public void openUri(String uri, java.util.function.Consumer<Boolean> opened) {
            if (stopped()) opened.accept(false);
            else addresses.open(uri, presentation.requestDisplay(), opened);
        }
        @Override public void postNotification(int peer, io.github.mekhontsev.magicdesk.hosted.HostedNotification notification) {
            if (!stopped()) notifications.post(peer, notification);
        }
        @Override public void withdrawNotification(int peer, int id) { if (!stopped()) notifications.withdraw(peer, id); }
        @Override public void trayItem(int peer, io.github.mekhontsev.magicdesk.hosted.HostedTrayItem item) {
            if (!stopped()) tray.item(peer, item);
        }
        @Override public void trayRemoved(int peer, int id) { if (!stopped()) tray.removed(peer, id); }
        @Override public void trayMenu(int peer, io.github.mekhontsev.magicdesk.hosted.HostedTrayMenu menu) {
            if (!stopped()) tray.menu(peer, menu);
        }
        @Override public void trayPeerClosed(int peer) {
            if (stopped()) return;
            tray.peerClosed(peer);
        }
        private void trayChanged() {
            if (stopped()) return;
            final boolean icons = tray.hasIcons();
            applicationLifetime.icons(icons);
            if (icons) MAIN.removeCallbacks(applicationTimeout);
            else if (ready() && application && applicationLifetime.quiescent()) close();
        }

        @Override public void notificationPeerClosed(int peer) {
            if (stopped()) return;
            notifications.peerClosed(peer);
        }
        @Override public synchronized void host(int taskId, long window, boolean focused) { hosts.put(taskId, window); presentation.claim(window); }
        @Override public synchronized void releaseHost(int taskId) { hosts.remove(taskId); }
        @Override public synchronized int hostTaskId(long window) {
            return hosts.entrySet().stream().filter(entry -> window == 0 || entry.getValue() == window)
                    .map(Map.Entry::getKey).findFirst().orElse(-1);
        }
        RecentApplicationStore.Entry recipe() { return recipe; }
        RecentApplicationStore.Entry windowRecipe(long window) {
            if (window == 0) return recipe;
            return windows().stream().anyMatch(item -> item.id() == window && item.parent() == 0) ? recipe : null;
        }
        long recipeWindow(String key) {
            if (stopped() || recipe == null || !recipe.key().equals(key)) return -1;
            return windows().stream().filter(item -> item.mapped() && item.parent() == 0).mapToLong(WaylandSession.Window::id)
                    .findFirst().orElse(applicationLifetime.hadWindows() ? -1 : 0);
        }
        synchronized boolean recordTaskUse(int taskId, RecentLaunchScope scope) {
            if (!hosts.containsKey(taskId)) return false;
            recordUse(scope); return true;
        }
        void recordUse(RecentLaunchScope scope) {
            if (Looper.myLooper() != Looper.getMainLooper()) { MAIN.post(() -> recordUse(scope)); return; }
            recentScope = scope;
            var entry = recipe;
            if (entry != null && applicationLifetime.hadWindows() && ready() && scope != null)
                RecentApplications.record(context, entry.usedAt(System.currentTimeMillis()), scope);
        }
        private void forgetRecipe(String termuxPackage, String path) {
            var entry = recipe;
            if (entry != null && entry.termuxPackage().equals(termuxPackage) && entry.sourcePath().equals(path)) recipe = null;
        }
        @Override public Intent windowIntent(Context context, long window) { return WaylandActivity.windowIntent(context, this, window); }
        @Override public io.github.mekhontsev.magicdesk.hosted.HostedWindowLayout layout(long window) {
            var info = windows().stream().filter(item -> item.id() == window).findFirst().orElse(null);
            return info == null ? io.github.mekhontsev.magicdesk.hosted.HostedWindowLayout.NONE
                    : new io.github.mekhontsev.magicdesk.hosted.HostedWindowLayout(info.parent(), info.width(), info.height(), info.constraints());
        }
        @Override public float unitScale(android.app.Activity activity) {
            return HostedStartupWindow.scale(activity, (float) HostedUiScale.adjust(HostedUiScale.resolve(activity), scalePercent));
        }
        WaylandSurfaceOutput surfaceOutput(WaylandSession.Output output) {
            return new WaylandSurfaceOutput(output, WaylandTouchSettings.enabled(context));
        }

        WaylandSession.Output openOutput(long window, int width, int height) {
            if (!ready()) throw new IllegalStateException("Wayland session is not ready");
            return renderer.openOutput(window, width, height);
        }
        io.github.mekhontsev.magicdesk.wayland.WaylandViewGeometry dependentGeometry(long window) {
            return renderer == null ? null : renderer.dependentGeometry(window);
        }
        WaylandShellBinding bindShell(ShellLayoutScope scope, int density, WaylandShellBinding.Listener listener) {
            if (!ready()) throw new IllegalStateException("Wayland session is not ready");
            if (!canIntegrateShell()) throw new IllegalStateException("Shell components require a separate retained graphics session");
            return new WaylandShellBinding(renderer, scope, density, listener);
        }
        boolean canIntegrateShell() { return !application && !desktop; }
        void closeWindow(long window, boolean force) {
            if (!ready()) return;
            renderer.closeWindow(window, force);
        }

        boolean claimWindowControl(long window, Object host) { return windowControlOwners.claim(window, host); }
        void releaseWindowControl(Object host) { if (windowControlOwners.release(host)) changed(); }
        void confirmFullscreen(long window, Object host, long serial, boolean actual) {
            if (ready() && windowControlOwners.owns(window, host)) renderer.confirmFullscreen(window, serial, actual);
        }
        void confirmMaximized(long window, Object host, long serial, boolean actual) {
            if (ready() && windowControlOwners.owns(window, host)) renderer.confirmMaximized(window, serial, actual);
        }
        void confirmInteraction(long window, Object host, io.github.mekhontsev.magicdesk.hosted.HostedWindowInteraction.State actual) {
            if (ready() && windowControlOwners.owns(window, host)) renderer.confirmMinimize(window, actual.serial());
        }
        @Override public void windowGesture(long window, io.github.mekhontsev.magicdesk.hosted.HostedWindowGesture gesture) {
            if (!stopped()) for (var listener : listeners) listener.windowGesture(window, gesture);
        }

        void execute(String command, String directory) {
            if (!execution.canExecuteHostCommand())
                throw new IllegalStateException("Open another application through the selected Linux environment");
            launchCommand(command, directory, false);
        }

        private void commandFinished(boolean startup, int code, String output, Throwable failure) {
            MAIN.post(() -> {
                if (stopped()) return;
                if (startup) applicationLifetime.completeLaunch();
                if (failure != null || code != 0) presentationFailed(failure != null ? failure
                        : new IOException("Wayland command exited (" + code + "): " + output));
                else changed();
            });
        }

        private void launchCommand(String command, String directory, boolean startup) {
            if (command == null || command.isBlank()) throw new IllegalArgumentException("Missing Wayland command");
            if (!ready()) throw new IllegalStateException("Wayland session is not ready");
            String cwd = DesktopExecWorkingDirectory.normalize(directory);
            if (execution.hasNamedEndpoint() || execution.hasRoutedEndpoint()) {
                var commandSlot = resources.reserve();
                WORK.execute(() -> {
                    try {
                        if (stopped()) { commandSlot.close(); return; }
                        commandSlot.attach(execution.startEndpointClient(socket, command, cwd, (code, output, clientError) -> {
                            commandSlot.close();
                            commandFinished(startup, code, output, clientError);
                        }));
                    } catch (RuntimeException startError) { commandSlot.close(); commandFinished(startup, -1, "", startError); }
                });
                return;
            }
            WaylandSession current = renderer;
            var transfer = resources.reserve();
            var connection = current.connect();
            transfer.attach(() -> connection.cancel(false));
            connection.whenComplete((fd, failure) -> MAIN.post(() -> {
                transfer.close();
                if (failure != null) { if (!stopped()) presentationFailed(failure); return; }
                if (stopped() || current != renderer) { try { fd.close(); } catch (IOException ignored) { } return; }
                var handoffSlot = resources.reserve();
                var commandSlot = resources.reserve();
                try {
                    WaylandClientLaunch handoff = new WaylandClientLaunch(context, fd, execution.commands.uid);
                    handoffSlot.attach(handoff::close);
                    handoff.transferred().whenComplete((value, deliveryError) -> {
                        handoffSlot.close();
                        if (deliveryError != null) {
                            commandSlot.close();
                            if (!stopped()) MAIN.post(() -> presentationFailed(deliveryError));
                        }
                    });
                    WORK.execute(() -> {
                        try {
                            if (stopped()) { commandSlot.close(); return; }
                            commandSlot.attach(execution.startClient(handoff, command, cwd, (code, output, clientError) -> {
                                commandSlot.close();
                                handoffSlot.close();
                                commandFinished(startup, code, output, clientError);
                            }));
                        } catch (RuntimeException startError) {
                            commandSlot.close(); handoffSlot.close(); commandFinished(startup, -1, "", startError);
                        }
                    });
                } catch (IOException | RuntimeException startError) {
                    try { fd.close(); } catch (IOException ignored) { }
                    commandSlot.close(); handoffSlot.close(); presentationFailed(startError);
                }
            }));
        }

        @Override public void changed() {
            if (Looper.myLooper() != Looper.getMainLooper()) { MAIN.post(this::changed); return; }
            var session = GraphicalSessions.find(id());
            if (session != null) session.refresh();
            var snapshot = windows();
            boolean first = !applicationLifetime.hadWindows();
            applicationLifetime.windows(!snapshot.isEmpty(), snapshot.stream().anyMatch(WaylandSession.Window::mapped));
            if (ready() && applicationLifetime.hadWindows() && first) {
                MAIN.removeCallbacks(applicationTimeout);
                recordUse(recentScope);
            }
            if (ready() && application && applicationLifetime.quiescent()) { close(); return; }
            presentation.retain(windows().stream().map(WaylandSession.Window::id).collect(java.util.stream.Collectors.toSet()));
            windowControlOwners.retain(windows().stream().map(WaylandSession.Window::id).toList());
            for (var listener : listeners) listener.changed();
            if (ready()) for (var window : windows()) if (window.mapped()) presentation.present(window.id());
            GraphicalSessions.changed(id(), "changed");
        }
        @Override public void frame(long output, int width, int height) {
            for (var listener : listeners) listener.frame(output, width, height);
        }
        @Override public void textInputChanged(long output) {
            for (var listener : listeners) listener.textInputChanged(output);
        }
        @Override public void cursor(long output, android.graphics.Bitmap image, int hotspotX, int hotspotY, boolean hidden) {
            for (var listener : listeners) listener.cursor(output, image, hotspotX, hotspotY, hidden);
        }
        @Override public void geometryChanged(long window) {
            for (var listener : listeners) listener.geometryChanged(window);
            GraphicalSessions.changed(id(), "geometry_changed");
        }
        @Override public void failed(long output, String message) { fail(new IOException(message)); }
        @Override public void presentationChanged() { changed(); }
        @Override public void observationChanged() { GraphicalSessions.changed(id(), "hosts_changed"); }
        @Override public void presentationFailed(Throwable failure) {
            if (stopped()) return;
            error = ShellAccess.usefulMessage(failure);
            DesktopAutomationEventJournal.record("wayland", "operation_failed", false, "session=" + id() + " detail=" + error);
            changed();
        }
        private void fail(Throwable failure) { MAIN.post(() -> end("FAILED", ShellAccess.usefulMessage(failure))); }
        void close() {
            if (Looper.myLooper() == Looper.getMainLooper()) end("CLOSED", "");
            else MAIN.post(() -> end("CLOSED", ""));
        }
        private void unregister() { if (registered) { registered = false; context.unregisterReceiver(admission); } }
        private void end(String next, String message) {
            if (stopped()) return;
            state = next; error = message;
            synchronized (SESSIONS) { SESSIONS.remove(id(), this); }
            MAIN.removeCallbacks(timeout);
            MAIN.removeCallbacks(applicationTimeout);
            ResourceCleanup.run(notifications::close, tray::close, presentation::close, offscreen::close,
                    this::unregister, () -> {
                var connection = renderer;
                renderer = null;
                if (connection != null) connection.close();
            }, resources::close, () -> DesktopAutomationEventJournal.record(
                    "wayland", "session_ended", message.isEmpty(), "session=" + id() + " " + message), this::changed);
        }
    }

    private WaylandSessions() { }
}
