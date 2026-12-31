package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.View;
import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import io.github.mekhontsev.magicdesk.hosted.HostedWindowLayout;

/** Session-owned presentation reservations, independent of which viewer currently has focus. */
final class HostedWindowPresentation {
    interface ContentHost extends HostedKeyboardShortcuts.Host {
        long hostedWindowId();
        HostedSurfaceView hostedSurface();
        boolean wholeDesktopViewer();

        @Override default boolean acceptsHostedShortcuts() {
            return wholeDesktopViewer() && hostedSurface() != null;
        }
        @Override default HostedKeyboardShortcuts.Target keyboardShortcuts() {
            return hostedSurface().keyboardShortcuts();
        }
    }
    record Observation(int taskId, int displayId, long windowId, boolean focused,
            boolean attached, boolean wholeDesktop, HostedSurfaceView.Geometry geometry) { }
    interface Session {
        boolean ready();
        boolean containsWindow(long window);
        void host(int taskId, long window, boolean focused);
        void releaseHost(int taskId);
        int hostTaskId(long window);
        Intent windowIntent(Context context, long window);
        void presentationChanged();
        default void observationChanged() { }
        void presentationFailed(Throwable error);
        default boolean backgroundOutput() { return false; }
        default void viewerAttached() { }
        default HostedWindowLayout layout(long window) { return HostedWindowLayout.NONE; }
        default float unitScale(Activity activity) { return 1; }
    }
    private final Context context;
    private final Session session;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Long> presented = new HashSet<>();
    private final Map<Long, HostedWindowSizing> clientSizes = new HashMap<>();
    private Host source;
    private ToolApplications.WindowPlacement placement;
    private final Map<Integer, Host> hosts = new HashMap<>();
    private final Map<Long, Launch> pending = new HashMap<>();
    private boolean closed;
    private boolean launching;
    private final Set<Runnable> viewerListeners = new HashSet<>();

    void watchViewer(Runnable listener) { viewerListeners.add(listener); }
    void unwatchViewer(Runnable listener) { viewerListeners.remove(listener); }
    void viewerChanged() {
        if (!viewerListeners.isEmpty()) java.util.List.copyOf(viewerListeners).forEach(Runnable::run);
    }

    private final class Host implements View.OnLayoutChangeListener, View.OnAttachStateChangeListener {
        long generation;
        int display = Display.INVALID_DISPLAY;
        DisplayConnections.Watch connection;
        boolean detaching;
        ToolApplications.WindowPlacement placement;
        WeakReference<Activity> activity;
        View observed;

        void observe(HostedSurfaceView surface) {
            if (observed == surface) return;
            releaseObservation();
            observed = surface;
            if (surface != null) {
                session.viewerAttached();
                surface.addOnLayoutChangeListener(this);
                surface.addOnAttachStateChangeListener(this);
            }
        }

        @Override public void onLayoutChange(View view, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            if (view != observed) return;
            applyClientSize(activity.get(), this);
            session.observationChanged();
        }

        @Override public void onViewAttachedToWindow(View view) { session.observationChanged(); }
        @Override public void onViewDetachedFromWindow(View view) { session.observationChanged(); }

        boolean follow(int id, boolean desktop) {
            boolean externalViewer = desktop && id != Display.DEFAULT_DISPLAY;
            if (display == id && externalViewer == (connection != null)) return true;
            // Android can move the task to the phone before notifying us of removal.
            if (connection != null && !connection.connected()) return false;
            disconnect();
            display = id;
            placement = null;
            if (externalViewer) {
                connection = DisplayConnections.watch(id, () -> detach(this));
                if (!connection.connected()) return false;
            }
            DisplayTaskRecents.hostChanged();
            return true;
        }

        void disconnect() {
            if (connection != null) connection.close();
            connection = null;
        }

        void releaseObservation() {
            generation++;
            if (observed != null) {
                observed.removeOnLayoutChangeListener(this);
                observed.removeOnAttachStateChangeListener(this);
                observed = null;
            }
        }
    }

    HostedWindowPresentation(Context context, Session session) {
        this.context = context; this.session = session;
    }

    void host(Activity activity) {
        if (closed || activity.isFinishing() || activity.isDestroyed()) return;
        int task = activity.getTaskId();
        Host host = hosts.get(task);
        if (host != null && host.activity.get() == activity) {
            refreshHost(activity, host);
            return;
        }
        if (host != null && host.activity.get() != null) {
            releaseHost(task, host);
            if (host.detaching) host = null;
        }
        if (host == null) {
            host = new Host();
            hosts.put(task, host);
        }
        host.activity = new WeakReference<>(activity);
        if (host.detaching) {
            activity.finishAndRemoveTask();
            return;
        }
        refreshHost(activity, host);
    }

    boolean ownsHost(Activity activity) {
        Host host = hosts.get(activity.getTaskId());
        return host != null && !host.detaching && host.activity.get() == activity;
    }

    void updateClient(Activity activity, long window, boolean focused) {
        if (ownsHost(activity)) session.host(activity.getTaskId(), window, focused);
    }

    void refreshHost(Activity activity) {
        Host host = hosts.get(activity.getTaskId());
        if (host != null && host.activity.get() == activity && !activity.isFinishing() && !activity.isDestroyed())
            refreshHost(activity, host);
    }

    private void refreshHost(Activity activity, Host host) {
        if (host.detaching) return;
        Display display = activity.getDisplay();
        if (display == null) return;
        int id = display.getDisplayId();
        boolean desktop = activity instanceof ContentHost content && content.wholeDesktopViewer();
        if (!host.follow(id, desktop)) {
            detach(host);
            return;
        }
        source = host;
        placement = host.placement;
        if (activity instanceof ContentHost content) host.observe(content.hostedSurface());
        session.observationChanged();
        // A whole desktop borrows an output; it never needs Android client replacement geometry.
        if (desktop) { viewerChanged(); return; }
        int task = activity.getTaskId();
        long version = ++host.generation;
        TaskCommandQueue.execute(() -> {
            try {
                var captured = ToolApplications.windowPlacement(id, task);
                main.post(() -> {
                    if (closed || hosts.get(task) != host || host.generation != version
                            || !shown(activity) || activity.getDisplay().getDisplayId() != id) return;
                    host.placement = captured;
                    applyClientSize(activity, host);
                    if (source == host) placement = captured;
                    session.presentationChanged();
                });
            } catch (java.io.IOException | RuntimeException error) {
                // A closing/moving host may lose its task; keep the last verified destination.
            }
        });
    }

    void claim(long window) {
        if (window == 0) return;
        presented.add(window);
        pending.remove(window);
    }
    void claimSized(long window) { claim(window); clientSizes.putIfAbsent(window, new HostedWindowSizing(session.layout(window))); }
    void beginLaunch() { launching = true; }
    void endLaunch() { launching = false; session.presentationChanged(); }
    void detach(long window) {
        for (var host : java.util.List.copyOf(hosts.values())) {
            var activity = host.activity.get();
            if (activity instanceof ContentHost content && content.hostedWindowId() == window)
                detach(host);
        }
    }
    /** Main thread. The display of {@link #requestHost()}, or -1 when no host is shown. */
    int requestDisplay() {
        Activity host = requestHost();
        return host == null ? -1 : host.getDisplay().getDisplayId();
    }
    /** Main thread. A focused host, else the latest live host; null when none is shown. */
    Activity requestHost() {
        Host latest = null;
        for (var host : hosts.values()) {
            Activity activity = host.activity.get();
            if (host.detaching || !shown(activity)) continue;
            if (activity.hasWindowFocus()) return activity;
            if (latest == null || host == source) latest = host;
        }
        return latest == null ? null : latest.activity.get();
    }
    private static boolean shown(Activity activity) {
        return activity != null && !activity.isDestroyed() && !activity.isFinishing() && activity.getDisplay() != null;
    }
    boolean hasFocusedHost() {
        for (var host : hosts.values()) {
            Activity activity = host.activity.get();
            if (!host.detaching && shown(activity) && activity.hasWindowFocus()) return true;
        }
        return false;
    }
    private ContentHost liveContent(Host host) {
        if (host == null || host.detaching) return null;
        Activity activity = host.activity.get();
        return activity instanceof ContentHost content && !activity.isDestroyed() && !activity.isFinishing()
                ? content : null;
    }

    int liveWindowCount() {
        int count = 0;
        for (var host : hosts.values()) if (liveContent(host) != null) count++;
        return count;
    }

    java.util.List<Observation> observations() {
        var result = new java.util.ArrayList<Observation>();
        for (var entry : hosts.entrySet()) {
            Activity activity = entry.getValue().activity.get();
            ContentHost content = liveContent(entry.getValue());
            if (content == null) continue;
            var surface = content.hostedSurface();
            result.add(new Observation(entry.getKey(), activity.getDisplay() == null ? -1 : activity.getDisplay().getDisplayId(),
                    content.hostedWindowId(), activity.hasWindowFocus(), surface != null && surface.isAttachedToWindow(),
                    content.wholeDesktopViewer(), surface == null ? null : surface.geometry()));
        }
        return java.util.List.copyOf(result);
    }

    int viewerTask(int display, long window) {
        for (var entry : hosts.entrySet()) {
            var content = liveContent(entry.getValue());
            // A nested Wayland desktop can be selected as zero or by its live toplevel.
            if (content != null && content.wholeDesktopViewer() && (window == 0 || window == content.hostedWindowId())
                    && BuiltInWindowRegistry.outputFor(entry.getValue().display, entry.getKey()) == display)
                return entry.getKey();
        }
        return -1;
    }

    void detachViewer(int taskId) {
        var host = hosts.get(taskId);
        ContentHost content = liveContent(host);
        if (content == null || !content.wholeDesktopViewer())
            throw new IllegalArgumentException("Select a live whole-desktop viewer task");
        detach(host);
    }
    void detachHost(Activity activity) {
        var host = hosts.get(activity.getTaskId());
        if (host != null && host.activity.get() == activity) detach(host);
    }

    private void detach(Host host) {
        if (host.detaching) return;
        host.detaching = true;
        host.disconnect();
        host.releaseObservation();
        if (source == host) { source = null; placement = null; }
        Activity activity = host.activity.get();
        if (activity != null && !activity.isFinishing()) activity.finishAndRemoveTask();
        viewerChanged();
        session.observationChanged();
    }
    boolean hasOutputs() {
        return hosts.values().stream().anyMatch(host -> host.activity.get() instanceof ContentHost);
    }
    void detachOutputs() {
        source = null; placement = null;
        presented.clear(); pending.clear();
        for (var host : java.util.List.copyOf(hosts.values()))
            if (host.activity.get() instanceof ContentHost || host.activity.get() == null) detach(host);
    }
    boolean isClosed() { return closed; }
    void retain(Set<Long> windows) {
        presented.retainAll(windows); pending.keySet().retainAll(windows); clientSizes.keySet().retainAll(windows);
    }
    void close() {
        closed = true; presented.clear(); pending.clear(); clientSizes.clear();
        hosts.forEach((task, host) -> {
            host.disconnect();
            if (host.activity.get() != null) releaseHost(task, host);
        });
        hosts.clear(); source = null; placement = null;
        viewerChanged();
        session.observationChanged();
    }

    void hostRemoved(Activity activity, long window, boolean clientCloseRequested) {
        int task = activity.getTaskId();
        Host host = hosts.get(task);
        if (host == null || host.activity.get() != activity) return;
        // A relaunch replaces the Activity, not the task's display connection.
        if (!(activity instanceof ContentHost) || !activity.isChangingConfigurations()) {
            hosts.remove(task);
            host.disconnect();
        }
        releaseHost(task, host);
        if (source == host) source = null;
        viewerChanged();
        session.observationChanged();
        if (session.backgroundOutput()) { session.presentationChanged(); return; }
        if (closed || activity.isChangingConfigurations() || host.detaching || !clientCloseRequested || window == 0 || pending.containsKey(window)) return;
        final DesktopLaunchPresentation replacement;
        final Intent replacementIntent = intent(window);
        try {
            if (host.placement == null) throw new IllegalStateException("Host placement is unavailable");
            replacement = ToolApplications.replacementPresentation(activity, host.placement);
            SystemBarInsets.preserveCaption(activity, replacementIntent);
        } catch (RuntimeException error) {
            session.presentationFailed(error);
            return;
        }
        // Let teardown finish, then use the current catalog. No guessed client-response delay.
        var launch = new Launch(window);
        main.post(() -> {
            if (pending.get(window) != launch) return;
            if (!session.ready() || !session.containsWindow(window) || session.hostTaskId(window) >= 0) {
                pending.remove(window);
                return;
            }
            if (!ShellAccess.isReady()) {
                launch.onComplete(new IllegalStateException("Cannot restore the closed application host automatically"));
                return;
            }
            presented.add(window);
            var captured = host.placement;
            try {
                ToolApplications.open(context, replacementIntent, captured.target(), captured.uniqueId(), replacement, launch);
            } catch (RuntimeException error) { launch.onComplete(error); }
        });
    }

    private Intent intent(long window) {
        return session.windowIntent(context, window);
    }

    private void releaseHost(int taskId, Host host) {
        host.releaseObservation();
        host.activity.clear();
        session.releaseHost(taskId);
    }

    private void applyClientSize(Activity activity, Host host) {
        if (closed || host.detaching || !(activity instanceof ContentHost content)) return;
        long window = content.hostedWindowId();
        var sizing = clientSizes.get(window);
        if (sizing != null) sizing.apply(activity, host.placement, session.layout(window), session.unitScale(activity),
                () -> main.post(() -> {
                    if (hosts.get(activity.getTaskId()) == host && host.activity.get() == activity)
                        applyClientSize(activity, host);
                }));
    }

    boolean present(long window) {
        if (closed || session.backgroundOutput()) return false;
        if (presented.contains(window)) {
            var host = hosts.get(session.hostTaskId(window));
            var activity = host == null ? null : host.activity.get();
            if (activity != null) applyClientSize(activity, host);
            return false;
        }
        if (launching) return false;
        Activity activity = source == null ? null : source.activity.get();
        var layout = session.layout(window);
        Host parent = layout.parent() == 0 ? null : hosts.get(session.hostTaskId(layout.parent()));
        Activity parentActivity = parent == null || parent.activity == null ? null : parent.activity.get();
        if (shown(parentActivity) && !parent.detaching) activity = parentActivity;
        boolean live = shown(activity);
        if (!live && (placement == null || !ShellAccess.isReady())) return false;
        presented.add(window);
        var intent = intent(window);
        var done = new Launch(window);
        try {
            if (live) {
                float scale = session.unitScale(activity);
                var bounds = ToolApplications.hostedWindowPresentation(activity, layout, scale);
                if (bounds != null) clientSizes.put(window, new HostedWindowSizing());
                ToolApplications.openSibling(activity, intent, bounds, done);
            }
            else ToolApplications.open(context, intent, placement.target(), placement.uniqueId(), placement.presentation(), done);
        } catch (RuntimeException error) { done.onComplete(error); }
        return true;
    }

    /** A late completion must not release or fail the next launch with the same window ID. */
    private final class Launch implements BuiltInWindowLauncher.Callback {
        private final long window;

        Launch(long window) {
            this.window = window;
            pending.put(window, this);
        }

        @Override public void onComplete(Throwable error) {
            if (pending.remove(window, this) && error != null && session.ready() && session.containsWindow(window))
                session.presentationFailed(error);
        }
    }
}
