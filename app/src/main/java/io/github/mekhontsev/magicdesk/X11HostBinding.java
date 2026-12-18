package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.x11.X11Session;
import io.github.mekhontsev.magicdesk.x11.X11WindowManagement;

/** One Android host's borrowed resources. Session, density, clipboard and fullscreen keep their own policies. */
final class X11HostBinding implements X11Sessions.Listener {
    private final HostedViewerActivity activity;
    private final HostedSurfaceView surface;
    private final X11Sessions.Session session;
    private final boolean application;
    private final Runnable changed;
    private X11Session.Output output;
    private HostedContentExchange exchange;
    HostedContentExchange exchange() { return exchange; }
    private HostedContentExchange dependentExchange;
    private HostedFamilyWindows family;
    private X11Session.Output dependentOutput;
    private volatile HostedFullscreen fullscreen;
    private HostedWindowCommands commands;
    private HostedTaskRequests taskRequests;
    private X11WindowManagement.Request fullscreenRequest;
    private long window;
    private boolean closed;

    X11HostBinding(HostedViewerActivity activity, HostedSurfaceView surface, X11Sessions.Session session,
            long window, boolean application, Runnable changed) {
        this.activity = activity;
        this.surface = surface;
        this.session = session;
        this.window = window;
        this.application = application;
        this.changed = changed;
        session.listen(this);
        try {
            session.presentation.updateClient(activity, window, activity.hasWindowFocus());
            updateDensity();
        } catch (RuntimeException | Error failure) {
            ResourceCleanup.rollback(failure, () -> close(false));
            throw failure;
        }
    }

    void refresh(long window, boolean present) {
        if (closed) return;
        if (this.window != window) {
            ResourceCleanup.run(this::releaseWindowControl, this::releaseOutput);
        }
        this.window = window;
        session.presentation.updateClient(activity, window, activity.hasWindowFocus());
        if (present && output == null) {
            try {
                output = session.openOutput(window);
                surface.bind(new X11SurfaceOutput(output));
                surface.gamepads(session.execution.gamepads());
                exchange = new HostedContentExchange(activity, surface, new X11ContentExchange(activity, session, output));
                if (window != 0) family = new HostedFamilyWindows(activity, surface, new HostedFamilyWindows.Backend() {
                    @Override public HostedShellOutput borrow(java.util.function.Consumer<HostedFamilyGeometry> changed,
                            java.util.function.Consumer<Throwable> failed) {
                        dependentOutput = output.borrowDependents(geometry -> changed.accept(new HostedFamilyGeometry(
                                geometry.width(), geometry.height(), bounds(geometry.paint()), geometry.inputComplete(),
                                geometry.input().stream().map(X11HostBinding::bounds).toList())));
                        return new X11SurfaceOutput(dependentOutput);
                    }
                    @Override public void mounted(HostedSurfaceView view) {
                        view.gamepads(session.execution.gamepads());
                        dependentExchange = new HostedContentExchange(activity, view,
                                new X11ContentExchange(activity, session, dependentOutput));
                        updateExchangeFocus();
                    }
                    @Override public void unmounted() {
                        var previous = dependentExchange;
                        dependentExchange = null;
                        if (previous != null) previous.close();
                    }
                    @Override public void released() { dependentOutput = null; }
                    @Override public void focus(boolean focused, boolean dependent) {
                        if (output == null) return;
                        if (focused) output.focus();
                        else if (dependentOutput != null) output.blurFamily();
                        session.presentation.updateClient(activity, X11HostBinding.this.window, focused);
                        updateExchangeFocus();
                    }
                });
                surface.requestFocus();
            } catch (RuntimeException | Error error) {
                ResourceCleanup.rollback(error, this::releaseOutput);
                throw error;
            }
        } else if (!present && output != null) releaseOutput();
        updateExchangeFocus();
        updateWindowControl();
        if (family != null) family.refresh();
    }

    private static ShellBounds bounds(io.github.mekhontsev.magicdesk.x11.X11ShellSurface.Rect rect) {
        return new ShellBounds(rect.left(), rect.top(), rect.right(), rect.bottom());
    }

    private void updateWindowControl() {
        X11Session.Window info = window == 0 ? null
                : session.windows().stream().filter(item -> item.id() == window).findFirst().orElse(null);
        if (output == null || info == null || !info.management().managed() || !session.claimWindowControl(window, this)) {
            releaseWindowControl();
            return;
        }
        if (fullscreen == null) fullscreen = new HostedFullscreen(activity, surface,
                actual -> session.confirmFullscreen(window, this, fullscreenRequest, new X11WindowManagement.State(actual)));
        if (commands == null) commands = new HostedWindowCommands(activity, surface,
                (serial, actual) -> session.confirmMaximized(window, this, serial, actual));
        if (taskRequests == null) taskRequests = new HostedTaskRequests(activity, session.presentation::hasFocusedHost,
                actual -> session.confirmInteraction(window, this, actual));
        taskRequests.update(info.management().interaction());
        var maximize = info.management().maximization();
        commands.update(Integer.toUnsignedLong(maximize.serial()), maximize.requested(), info.layout().constraints(), 1);
        X11WindowManagement.Request request = info.management().request();
        if (fullscreenRequest == null || fullscreenRequest.serial() != request.serial()) {
            fullscreenRequest = request;
            fullscreen.request(request.fullscreen());
        } else fullscreen.changed();
    }

    BuiltInWindowRegistry.ImmersiveRequest immersiveRequest() {
        HostedFullscreen current = fullscreen;
        return current == null ? null : current.snapshot();
    }

    void rejectImmersive() { if (!closed && fullscreen != null) fullscreen.reject(); }

    private void releaseWindowControl() {
        if (taskRequests == null && commands == null && fullscreen == null) {
            session.releaseWindowControl(this);
            return;
        }
        var requests = taskRequests;
        var windowCommands = commands;
        var immersive = fullscreen;
        taskRequests = null;
        commands = null;
        fullscreen = null;
        fullscreenRequest = null;
        ResourceCleanup.run(() -> { if (requests != null) requests.close(); },
                () -> { if (windowCommands != null) windowCommands.close(); },
                () -> { if (immersive != null) immersive.close(); }, () -> session.releaseWindowControl(this));
    }

    void updateDensity() {
        if (closed || HostedStartupWindow.temporary(activity)) return;
        var display = activity.getDisplay();
        if (display != null) session.hostDensity(this,
                HostedViewerActivity.displayArea(activity).automatic(), display.getDisplayId(), activity.hasWindowFocus());
    }

    void focusChanged(boolean focused) {
        if (closed) return;
        updateDensity();
        if (family != null) family.focusChanged(); else session.presentation.updateClient(activity, window, focused);
        if (commands != null) commands.focusChanged();
        if (taskRequests != null) taskRequests.observe();
    }

    void presentationChanged() {
        if (closed) return;
        if (fullscreen != null) fullscreen.changed();
        if (commands != null) commands.observe();
        if (taskRequests != null) taskRequests.observe();
        if (family != null) family.refresh();
    }
    void updateExchangeFocus() {
        if (closed) return;
        if (exchange != null) exchange.focus(activity.hasWindowFocus());
        if (dependentExchange != null) dependentExchange.focus(family != null && family.focused() && !activity.hasWindowFocus());
    }
    boolean attention() { return taskRequests != null && taskRequests.attention(); }
    void visible(boolean visible) { if (taskRequests != null) taskRequests.visible(visible); }

    private void releaseExchange() {
        var previous = exchange;
        exchange = null;
        if (previous != null) previous.close();
    }

    private void releaseOutput() {
        var previousFamily = family;
        var previousOutput = output;
        family = null;
        output = null;
        dependentOutput = null;
        // Also covers a bind that failed before the SurfaceView could take ownership.
        ResourceCleanup.run(() -> { if (previousFamily != null) previousFamily.close(); }, this::releaseExchange,
                surface::release, () -> { if (previousOutput != null) previousOutput.close(); });
    }

    @Override public void onChanged() { if (!closed) changed.run(); }

    @Override public void onWindowGesture(long id, io.github.mekhontsev.magicdesk.hosted.HostedWindowGesture gesture) {
        if (!closed && id == window && commands != null && session.claimWindowControl(window, this)) commands.begin(gesture);
    }

    @Override public void onFrame(X11Session.Output source, int width, int height, boolean available) {
        if (!closed && source == output) surface.frame(available ? width : 0, available ? height : 0);
    }

    @Override public void onCursor(X11Session.Output source, X11Session.Cursor cursor) {
        if (!closed && source == output)
            surface.cursor(cursor.image(), cursor.hotspotX(), cursor.hotspotY(), cursor.hidden());
        else if (!closed && source == dependentOutput && family != null)
            family.cursor(cursor.image(), cursor.hotspotX(), cursor.hotspotY(), cursor.hidden());
    }

    boolean requestClose(boolean force) {
        if (closed || !session.presentation.ownsHost(activity)) return false;
        if (window != 0 && session.windows().stream().anyMatch(item -> item.id() == window)) {
            session.closeWindow(window, force);
            return true;
        }
        if (force || (application && window == 0)) session.close();
        return false;
    }

    void close(boolean finishing) {
        if (closed) return;
        boolean clientCloseRequested = false;
        // Direct Android removal cannot be vetoed; the session can replace a
        // removed client host while its close confirmation is still pending.
        if (finishing) {
            try { clientCloseRequested = requestClose(false); }
            catch (IllegalStateException ignored) { /* Disconnected session has no live close channel. */ }
            catch (RuntimeException | Error failure) {
                ResourceCleanup.rollback(failure, () -> retire(false));
                throw failure;
            }
        }
        retire(clientCloseRequested);
    }

    private void retire(boolean clientCloseRequested) {
        if (closed) return;
        closed = true;
        ResourceCleanup.run(this::releaseWindowControl, this::releaseExchange, () -> session.unlisten(this),
                () -> session.releaseDensity(this), this::releaseOutput,
                () -> session.presentation.hostRemoved(activity, window, clientCloseRequested));
    }
}
