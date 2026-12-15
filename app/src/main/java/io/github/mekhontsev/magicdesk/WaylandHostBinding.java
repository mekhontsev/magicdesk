package io.github.mekhontsev.magicdesk;

import android.view.Display;
import io.github.mekhontsev.magicdesk.wayland.WaylandSession;
import io.github.mekhontsev.magicdesk.wayland.WaylandViewGeometry;
import java.util.function.Consumer;

/** Android resources borrowed by one Wayland application host, independently of its server. */
final class WaylandHostBinding implements AutoCloseable {
    private final HostedSurfaceView surface;
    private final HostedViewerActivity activity;
    private final WaylandSessions.Session session;
    private final long window;
    private final WaylandSession.Output output;
    private final HostedFamilyWindows family;
    private WaylandSession.Output dependents;
    private HostedSurfaceView dependentSurface;
    private final HostedContentExchange exchange;
    private HostedContentExchange dependentExchange;
    private Consumer<HostedFamilyGeometry> geometry;
    private WaylandViewGeometry published;
    private int publishedWidth, publishedHeight;
    private boolean closed;
    private volatile HostedFullscreen fullscreen;
    private HostedWindowCommands commands;
    private HostedTaskRequests taskRequests;
    private long fullscreenSerial = -1;
    private final WaylandSurfaceOutput adapter;
    private int displayId = Display.DEFAULT_DISPLAY;

    WaylandHostBinding(HostedViewerActivity activity, HostedSurfaceView surface, WaylandSessions.Session session,
            long window, float scale) {
        this.surface = surface;
        this.activity = activity;
        this.session = session;
        this.window = window;
        output = session.openOutput(window, surface.getWidth(), surface.getHeight(), scale);
        try {
            updateDisplayTarget();
            boolean directTouch = WaylandTouchSettings.enabled(activity);
            adapter = new WaylandSurfaceOutput(output, directTouch);
            adapter.scale = scale;
            surface.bind(adapter);
            surface.gamepads(session.execution.gamepads());
            exchange = new HostedContentExchange(activity, surface, new WaylandContentExchange(activity, session, output));
            family = bindFamily(directTouch);
            surface.requestFocus();
            family.refresh();
            updateExchangeFocus();
        } catch (RuntimeException | Error failure) {
            ResourceCleanup.rollback(failure, this::close);
            throw failure;
        }
    }

    private HostedFamilyWindows bindFamily(boolean directTouch) {
        return new HostedFamilyWindows(activity, surface, new HostedFamilyWindows.Backend() {
            @Override public HostedShellOutput borrow(Consumer<HostedFamilyGeometry> changed, Consumer<Throwable> failed) {
                geometry = changed;
                published = null;
                dependents = output.borrowDependents(failed);
                // Cached protocol geometry is published after the borrow handle has reached its owner.
                surface.post(WaylandHostBinding.this::geometryChanged);
                return new WaylandSurfaceOutput(dependents, directTouch);
            }
            @Override public void focus(boolean focused, boolean dependent) {
                if (focused) (dependent && dependents != null ? dependents : output).focus(true);
                else {
                    output.focus(false);
                    if (dependents != null) dependents.focus(false);
                }
                updateExchangeFocus();
            }
            @Override public void mounted(HostedSurfaceView view) {
                view.gamepads(session.execution.gamepads());
                dependentSurface = view;
                dependentExchange = new HostedContentExchange(activity, view,
                        new WaylandContentExchange(activity, session, dependents));
                updateExchangeFocus();
            }
            @Override public void unmounted() {
                var previous = dependentExchange;
                dependentExchange = null; dependentSurface = null;
                if (previous != null) previous.close();
            }
            @Override public void released() { dependents = null; geometry = null; published = null; }
        });
    }

    void refresh(float scale) {
        adapter.scale = scale;
        refresh();
    }
    void refresh() {
        if (closed) return;
        updateDisplayTarget();
        family.refresh();
        geometryChanged();
        updateFullscreen();
    }
    void laidOut() {
        if (!closed) adapter.laidOut(surface.getWidth(), surface.getHeight());
    }
    private void updateDisplayTarget() {
        var display = activity.getDisplay();
        int nextId = display == null ? Display.DEFAULT_DISPLAY : display.getDisplayId();
        if (displayId != nextId) {
            displayId = nextId;
            output.display(nextId);
        }
    }
    void focusChanged() {
        if (!closed) {
            family.focusChanged(); updateExchangeFocus(); updateFullscreen();
            if (commands != null) commands.focusChanged();
        }
    }
    void windowGesture(io.github.mekhontsev.magicdesk.hosted.HostedWindowGesture gesture) {
        if (!closed && session.claimWindowControl(window, this) && commands != null) commands.begin(gesture);
    }
    private void updateExchangeFocus() {
        if (closed) return;
        exchange.focus(activity.hasWindowFocus());
        if (dependentExchange != null)
            dependentExchange.focus(family != null && family.focused() && !activity.hasWindowFocus());
    }
    private void updateFullscreen() {
        var info = session.windows().stream().filter(item -> item.id() == window).findFirst().orElse(null);
        if (info == null || !session.claimWindowControl(window, this)) return;
        if (commands == null) commands = new HostedWindowCommands(activity, surface,
                (serial, actual) -> session.confirmMaximized(window, this, serial, actual == io.github.mekhontsev.magicdesk.hosted.HostedMaximization.BOTH));
        commands.update(info.maximizeSerial(), info.maximized() ? io.github.mekhontsev.magicdesk.hosted.HostedMaximization.BOTH
                : io.github.mekhontsev.magicdesk.hosted.HostedMaximization.NONE, info.constraints(), adapter.scale);
        if (taskRequests == null) taskRequests = new HostedTaskRequests(activity, session.presentation::hasFocusedHost,
                actual -> session.confirmInteraction(window, this, actual));
        taskRequests.update(info.interaction());
        if (fullscreen == null) fullscreen = new HostedFullscreen(activity, surface,
                actual -> session.confirmFullscreen(window, this, fullscreenSerial, actual));
        if (fullscreenSerial != info.requestSerial()) {
            fullscreenSerial = info.requestSerial();
            fullscreen.request(info.fullscreen());
        } else fullscreen.changed();
    }
    BuiltInWindowRegistry.ImmersiveRequest immersiveRequest() { return fullscreen == null ? null : fullscreen.snapshot(); }
    void visible(boolean visible) { if (taskRequests != null) taskRequests.visible(visible); }
    void rejectImmersive() { if (!closed && fullscreen != null) fullscreen.reject(); }
    void frame(long id, int width, int height) { if (!closed && id == output.id) surface.frame(width, height); }
    void textInputChanged(long id) {
        if (closed) return;
        if (id == output.id) surface.textInputChanged();
        else if (dependents != null && id == dependents.id && dependentSurface != null) dependentSurface.textInputChanged();
    }
    void cursor(long id, android.graphics.Bitmap image, int hotspotX, int hotspotY, boolean hidden) {
        if (closed) return;
        if (id == output.id) surface.cursor(image, hotspotX, hotspotY, hidden);
        else if (dependents != null && id == dependents.id) family.cursor(image, hotspotX, hotspotY, hidden);
    }
    void geometryChanged() {
        if (closed || geometry == null) return;
        var next = session.dependentGeometry(window);
        var owner = session.windows().stream().filter(item -> item.id() == window).findFirst().orElse(null);
        if (next == null || owner == null) return;
        if (next == published && owner.width() == publishedWidth && owner.height() == publishedHeight) return;
        published = next;
        publishedWidth = owner.width(); publishedHeight = owner.height();
        geometry.accept(new HostedFamilyGeometry(owner.width(), owner.height(), bounds(next.paint()),
                next.inputComplete(), next.input().stream().map(WaylandHostBinding::bounds).toList()));
    }
    private static ShellBounds bounds(WaylandViewGeometry.Rect rect) {
        return new ShellBounds(rect.left(), rect.top(), rect.right(), rect.bottom());
    }
    @Override public void close() {
        if (closed) return;
        closed = true;
        var immersive = fullscreen;
        fullscreen = null;
        geometry = null;
        ResourceCleanup.run(() -> { if (commands != null) commands.close(); },
                () -> { if (taskRequests != null) taskRequests.close(); },
                () -> { if (immersive != null) immersive.close(); }, () -> session.releaseWindowControl(this),
                () -> { if (family != null) family.close(); }, () -> { if (exchange != null) exchange.close(); },
                surface::release, output::close);
    }
}
