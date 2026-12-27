package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/** Launch-owned window admission. Activities borrow clients; they never start their processes. */
final class HostedApplicationStartup {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, HostedApplicationStartup> PENDING = new HashMap<>();
    private final DesktopLaunchContext host;
    private final DesktopLaunchRequest request;
    private final GraphicalSessions.Session session;
    private final Context displayContext;
    private final HostedLaunchWindows windows = new HostedLaunchWindows();
    private final HostedLaunchDiagnostics diagnostics;
    private final Runnable listener = this::changed;
    private final Runnable deadline = this::windowReadinessExpired;
    private final ArrayList<DesktopActivityLaunchResult.Completion> completions = new ArrayList<>();
    private final ToolLaunchTarget destination;
    private enum Phase { SERVER, WINDOW, HOST, DONE }
    private Phase phase = Phase.SERVER;
    private DesktopActivityLaunchResult outcome;

    static HostedLaunchDiagnostics diagnostics(String sessionId) {
        synchronized (PENDING) {
            var pending = PENDING.get(sessionId);
            return pending == null ? null : pending.diagnostics;
        }
    }

    static boolean join(GraphicalSessions.Session session, DesktopLaunchContext host,
            DesktopActivityLaunchResult.Completion completion) {
        final HostedApplicationStartup pending;
        synchronized (PENDING) { pending = PENDING.get(session.id()); }
        if (pending == null) return false;
        host.onMain(() -> {
            if (pending.destination.displayId != host.destination().displayId
                    || pending.destination.desktop != host.destination().desktop) {
                var error = new IllegalStateException("Application startup is already assigned to another destination");
                if (completion == null) host.onFailure(pending.request, error);
                else completion.onComplete(DesktopActivityLaunchResult.failed(error));
            } else if (completion != null) {
                if (pending.phase == Phase.DONE) completion.onComplete(pending.outcome);
                else pending.completions.add(completion);
            }
        });
        return true;
    }

    static void start(DesktopLaunchContext host, DesktopLaunchRequest request,
            DesktopActivityLaunchResult.Completion completion) {
        host.onMain(() -> {
            try {
                if (host.isUnavailable()) throw new IllegalStateException("Launch host has closed");
                var destination = host.destination();
                if (!destination.desktop) OrdinaryActivityLaunch.requirePresentation(request.presentation);
                InteractiveActivityLaunch.requireDestination(host.context(), destination.displayId, host.destinationUniqueId());
                var display = host.context().getSystemService(DisplayManager.class).getDisplay(destination.displayId);
                if (display == null) throw new IllegalStateException("Launch display has disconnected");
                int type = android.view.WindowManager.LayoutParams.TYPE_APPLICATION;
                Context context = android.os.Build.VERSION.SDK_INT >= 31
                        ? host.context().createWindowContext(display, type, null)
                        : host.context().createDisplayContext(display).createWindowContext(type, null);
                var recipe = request.sourceShortcut == null ? null
                        : RecentApplications.describe(context, request.sourceShortcut, request.desktopFilePath);
                if (recipe != null) RecentApplications.requireEnvironment(context, recipe);
                var session = GraphicalSessions.startApplication(context, request, recipe);
                new HostedApplicationStartup(host, request, session, context, destination, completion).begin();
            } catch (java.io.IOException | RuntimeException error) {
                if (completion == null) host.onFailure(request, error);
                else completion.onComplete(DesktopActivityLaunchResult.failed(error));
            }
        });
    }

    private HostedApplicationStartup(DesktopLaunchContext host, DesktopLaunchRequest request,
            GraphicalSessions.Session session, Context context, ToolLaunchTarget destination,
            DesktopActivityLaunchResult.Completion completion) {
        this.host = host; this.request = request; this.session = session;
        diagnostics = new HostedLaunchDiagnostics(request.exec.graphics.desktop());
        this.displayContext = context; this.destination = destination;
        if (completion != null) completions.add(completion);
    }

    private void begin() {
        synchronized (PENDING) { PENDING.put(session.id(), this); }
        try {
            session.presentation().beginLaunch();
            session.listen(listener);
            if (host.cancellation() != null) host.cancellation().setOnCancelListener(() -> MAIN.post(() ->
                    complete(DesktopActivityLaunchResult.failed("Application launch cancelled"))));
            host.onStarted(request);
            changed();
        } catch (RuntimeException error) { complete(DesktopActivityLaunchResult.failed(error)); }
    }

    private void changed() {
        if (phase == Phase.DONE) return;
        try {
            var redirect = session.redirect();
            if (redirect != null) {
                if (phase == Phase.HOST) return;
                advance(Phase.HOST);
                GraphicalApplicationLaunch.reopen(host, request, redirect, result -> {
                    if (phase == Phase.DONE) return;
                    if (result.succeeded()) redirect.session().recordUse(redirect.window(), RecentLaunchScope.of(destination));
                    complete(result);
                });
                return;
            }
            if (session.stopped()) {
                complete(DesktopActivityLaunchResult.failed(session.error().isEmpty()
                        ? "Application ended before opening its main window" : session.error()));
                return;
            }
            if (phase == Phase.HOST || !session.ready()) return;
            String failure = session.lifetime().windowWaitFailure();
            if (!failure.isEmpty()) {
                String detail = diagnostics.localDetail();
                diagnostics.failed(session.protocol(), "command failed");
                complete(DesktopActivityLaunchResult.failed(failure, detail));
                return;
            }
            if (host.isUnavailable()) throw new IllegalStateException("Launch host has closed");
            if (request.exec.graphics.desktop() && session.protocol() == GraphicalProtocol.X11) {
                launch(0, true, false); return;
            }
            if (phase == Phase.SERVER) advance(Phase.WINDOW);
            var offers = windows.update(session.launchWindows());
            for (var offer : offers) launch(offer.id(), offer.primary(), offer.replacesTemporary());
        } catch (RuntimeException error) { complete(DesktopActivityLaunchResult.failed(error)); }
    }

    private void windowReadinessExpired() {
        if (phase != Phase.WINDOW || session.lifetime().hasIcons()) return;
        diagnostics.failed(session.protocol(), session.lifetime().launchFinished()
                ? "window timeout after launcher exit" : "window timeout before launcher completion");
        complete(DesktopActivityLaunchResult.failed(
                session.protocol() == GraphicalProtocol.X11 && session.lifetime().launchFinished()
                        ? "The command finished without a window on this X server. It may have reused an application already running on another server."
                        : session.protocol() + " application did not open a window"));
    }

    private void advance(Phase next) {
        if (phase == Phase.WINDOW) MAIN.removeCallbacks(deadline);
        phase = next;
        // EVENT_WAIT: a primary map or X11 redirect; expiry fails only the recipe's window request.
        if (next == Phase.WINDOW) MAIN.postDelayed(deadline, 60_000);
    }

    private void launch(long window, boolean primary, boolean replacesTemporary) {
        if (phase == Phase.DONE) return;
        if (primary) advance(Phase.HOST);
        var intent = session.windowIntent(host.context(), window);
        var presentation = request.presentation.withInstancePolicy(DesktopTaskInstancePolicy.CREATE_NEW);
        if (!primary) {
            var layout = session.windows().stream().filter(item -> item.id() == window).findFirst().orElseThrow().layout();
            float scale = session.protocol() == GraphicalProtocol.X11 ? 1
                    : HostedUiScale.measure(displayContext).adjusted(session.scalePercent());
            HostedStartupWindow.bind(intent, layout, scale,
                    !destination.desktop && presentation.mode != DesktopLaunchMode.WINDOWED);
            session.presentation().claimSized(window);
            presentation = destination.desktop
                    ? ToolApplications.hostedWindowPresentation(destination.displayId, layout, scale)
                    : presentation;
        } else if (replacesTemporary) session.presentation().detach(window);
        var target = AppLaunchTarget.explicit(host.context().getPackageName(), intent.getComponent().getClassName(), "");
        var launch = new DesktopLaunchRequest(request.name, request.icon,
                AndroidLaunchSpec.intent(target, intent.toUri(Intent.URI_INTENT_SCHEME)), null, null,
                presentation, request.arguments, request.desktopFilePath);
        if (!host.launchAndroid(launch, null, result -> {
            if (phase == Phase.DONE) return;
            // A splash can disappear before its Android launch receipt. It is not the main launch result.
            if (!primary) {
                if (phase == Phase.WINDOW && !result.succeeded() && session.launchWindows().stream()
                        .anyMatch(item -> item.id() == window && item.mapped())) complete(result);
            } else {
                if (result.succeeded()) session.recordUse(window, RecentLaunchScope.of(destination));
                complete(result);
            }
        })) complete(DesktopActivityLaunchResult.failed("Application window is unavailable"));
    }

    private void complete(DesktopActivityLaunchResult result) {
        if (phase == Phase.DONE) return;
        advance(Phase.DONE);
        outcome = result;
        synchronized (PENDING) { PENDING.remove(session.id(), this); }
        diagnostics.discard();
        ResourceCleanup.run(
                () -> { if (host.cancellation() != null) host.cancellation().setOnCancelListener(null); },
                () -> session.unlisten(listener),
                () -> { if (!result.succeeded()) session.close(); },
                () -> session.presentation().endLaunch(),
                () -> {
                    if (completions.isEmpty() && !result.succeeded())
                        host.onFailure(request, new IllegalStateException(result.error));
                    ResourceCleanup.all(completions, completion -> completion.onComplete(result), null);
                }, completions::clear);
    }
}
