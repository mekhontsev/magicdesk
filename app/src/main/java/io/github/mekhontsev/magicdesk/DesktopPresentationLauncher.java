package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Reuses or creates a portable workspace; presentation never owns its lifetime. */
final class DesktopPresentationLauncher {
    interface Callback { void onComplete(DesktopDisplayInfo source, String error); }
    private static Request sPending;
    private DesktopPresentationLauncher() { }

    static void start(Context context, DesktopDisplayInfo output, DesktopEngine engine, Callback callback) {
        final Handler main = new Handler(Looper.getMainLooper());
        final Context application = context.getApplicationContext();
        main.post(() -> {
            if (sPending != null) {
                if (sameDisplay(sPending.output, output) && sPending.engine == engine)
                    sPending.callbacks.add(callback);
                else callback.onComplete(null, "Another portable desktop launch is in progress");
                return;
            }
            final Request request = new Request(main, output, engine, callback);
            sPending = request;
            prepare(application, request);
        });
    }

    static boolean startingFor(DesktopDisplayInfo output) {
        return sPending != null && output != null && sameDisplay(sPending.output, output);
    }

    private static void prepare(Context context, Request request) {
        TaskCommandQueue.execute(() -> {
            try {
                if (request.engine == DesktopEngine.SYSTEM) {
                    RuntimeCapabilities.requireDesktop();
                    if (DesktopOperations.isSessionTransitionInProgress())
                        throw new IllegalStateException("Another desktop transition is in progress");
                } else if (!ShellAccess.isReady()) throw new IllegalStateException("Shell service is unavailable");
                final var catalog = DesktopDisplayCatalog.read();
                final DesktopDisplayInfo reference = DesktopDisplayCatalog.require(catalog, request.output.id, request.output.uniqueId);
                request.attachment = DisplayPresentations.forOutput(reference.id);
                if (request.attachment != null) {
                    if (!sameDisplay(reference, request.attachment.output))
                        throw new IllegalStateException("Presentation output changed");
                    final var attached = request.attachment.source;
                    request.source = DesktopDisplayCatalog.require(catalog, attached.id, attached.uniqueId);
                    request.main.post(() -> launch(context, request));
                    return;
                }
                final DisplayProfiles.CreationDefaults defaults = DisplayProfiles.desktopCreationDefaults(reference,
                        DisplayMetrics.DENSITY_DEVICE_STABLE);
                request.source = selectSource(reference, catalog, defaults.originProfileKey, request.engine);
                if (request.source != null) {
                    request.main.post(() -> launch(context, request));
                    return;
                }
                final VirtualDisplaySpec spec = defaults.spec(defaults.width, defaults.height, defaults.densityDpi, false);
                DisplayOperations.createDisplay(spec, false, (source, error) -> request.main.post(() -> {
                    request.source = source;
                    if (source == null || error != null) { request.finish(error == null ? "Display creation failed" : error); return; }
                    launch(context, request);
                }));
            } catch (Exception error) {
                request.main.post(() -> request.finish(ShellAccess.usefulMessage(error)));
            }
        });
    }

    private static DesktopDisplayInfo selectSource(DesktopDisplayInfo output,
            DesktopDisplayInfo[] catalog, String origin, DesktopEngine engine) throws IOException {
        final var parked = engine == DesktopEngine.MAGICDESK ? DisplayPresentations.parkedFor(output) : null;
        DesktopDisplayInfo best = null;
        int bestCount = Integer.MAX_VALUE;
        boolean bestOrigin = false;
        TaskRepository.Snapshot all = null;
        for (DesktopDisplayInfo candidate : catalog) {
            if (!candidate.owned || !"virtual".equals(candidate.source) || !candidate.canHostDesktop
                    || candidate.width != output.width || candidate.height != output.height
                    || !DisplayPresentations.canAttachOutput(candidate, output)) continue;
            boolean composed = BuiltInWindowRegistry.composed(candidate.id, candidate.uniqueId) != null;
            boolean managedDesktop = DesktopRuntimeBridge.hasWorkspace(candidate.id);
            if (engine == DesktopEngine.SYSTEM ? composed : managedDesktop) continue;
            if (composed && parked != null && sameDisplay(parked, candidate)) return candidate;
            int count = 0;
            if (managedDesktop) {
                if (all == null) all = TaskRepository.loadAllNow();
                if (!all.available) throw new IOException(all.error);
                final TaskRepository.Snapshot managed = MagicDeskRuntime.selectDesktopTaskSnapshot(candidate.id, all);
                if (!managed.available) throw new IOException(managed.error);
                count = (int) managed.tasks.stream().filter(task -> task.displayId == candidate.id
                        && DesktopManagedTaskPolicy.isManagedApplicationTask(task)).count();
            }
            final boolean sameOrigin = origin.equals(DisplayProfiles.origin(
                    DisplayProfileStore.load(DisplayProfiles.key(candidate), candidate.densityDpi)));
            // A live windowed shell from this output beats an empty source, but not its exact parked binding.
            if (composed && sameOrigin) count = -1;
            if (best == null || count < bestCount || count == bestCount
                    && (sameOrigin && !bestOrigin || sameOrigin == bestOrigin && candidate.id < best.id)) {
                best = candidate;
                bestCount = count;
                bestOrigin = sameOrigin;
            }
        }
        return best;
    }

    private static void launch(Context context, Request request) {
        try {
            request.engine.show(context, request.source, failure -> request.main.post(() -> {
                if (failure != null) { request.finish(ShellAccess.usefulMessage(failure)); return; }
                // The selected engine must own a live workspace before the viewer takes the output.
                DisplayPresentations.attachForDesktop(context, request.source, request.output, request.attachment,
                        error -> request.main.post(() -> request.finish(error == null ? null : ShellAccess.usefulMessage(error))));
            }));
        } catch (RuntimeException error) { request.finish(ShellAccess.usefulMessage(error)); }
    }

    private static boolean sameDisplay(DesktopDisplayInfo first, DesktopDisplayInfo second) {
        return first.id == second.id && first.uniqueId.equals(second.uniqueId);
    }

    private static final class Request {
        final Handler main;
        final DesktopDisplayInfo output;
        final DesktopEngine engine;
        final List<Callback> callbacks = new ArrayList<>();
        DesktopDisplayInfo source;
        DisplayPresentations.Session attachment;
        boolean finished;
        Request(Handler main, DesktopDisplayInfo output, DesktopEngine engine, Callback callback) {
            this.main = main;
            this.engine = engine;
            this.output = output;
            callbacks.add(callback);
        }
        void finish(String error) {
            if (finished) return;
            finished = true;
            sPending = null;
            for (Callback callback : callbacks) callback.onComplete(source,
                    error == null || source == null ? error : retained(source, error));
        }
    }

    private static String retained(DesktopDisplayInfo source, String error) {
        return "Display " + source.id + " [" + source.uniqueId + "] retained: " + error;
    }
}
