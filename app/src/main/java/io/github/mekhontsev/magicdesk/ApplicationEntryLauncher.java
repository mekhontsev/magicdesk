package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Dispatches Desktop Entry recipes independently of their UI or automation caller. */
final class ApplicationEntryLauncher {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static void launch(Context context, DesktopLaunchRequest request, ToolLaunchTarget target,
            String uniqueId, BooleanSupplier alive, Consumer<Throwable> complete) {
        launch(context, request, target, uniqueId, null, alive, complete);
    }

    static void launch(Context context, DesktopLaunchRequest request, ToolLaunchTarget target,
            String uniqueId, android.os.CancellationSignal cancellation, BooleanSupplier alive, Consumer<Throwable> complete) {
        Consumer<Throwable> finish = finishOnMain(alive, complete);
        TaskCommandQueue.execute(() -> {
            try {
                target.requireCurrent(DesktopRuntimeBridge::hasWorkspace);
                InteractiveActivityLaunch.requireDestination(context, target.displayId, uniqueId);
                MAIN.post(() -> {
                    if (!alive.getAsBoolean()) return;
                    DesktopActivityLaunchResult.Completion done = result -> finish.accept(result.succeeded()
                            ? null : new IllegalStateException(result.error));
                    try {
                        if (target.desktop) DesktopRuntimeBridge.launchAutomationRequest(request, target.displayId, done);
                        else new DesktopLaunchCoordinator(new StandaloneDesktopLaunchContext(
                                context, target.displayId, uniqueId, cancellation)).launch(request, done);
                    } catch (RuntimeException error) { finish.accept(error); }
                });
            } catch (java.io.IOException | RuntimeException error) {
                finish.accept(error);
            }
        });
    }

    private static Consumer<Throwable> finishOnMain(BooleanSupplier alive, Consumer<Throwable> complete) {
        var recipient = new java.util.concurrent.atomic.AtomicReference<>(complete);
        return error -> {
            var callback = recipient.getAndSet(null);
            if (callback == null) return;
            Runnable deliver = () -> { if (alive.getAsBoolean()) callback.accept(error); };
            if (Looper.myLooper() == Looper.getMainLooper()) deliver.run();
            else MAIN.post(deliver);
        };
    }

    static DesktopLaunchRequest present(DesktopLaunchRequest request, ToolLaunchTarget target,
            DesktopLaunchPresentation presentation) {
        DesktopLaunchPresentation selected = presentation.mode != DesktopLaunchMode.AUTO ? presentation
                : target.desktop ? request.presentation.withInstancePolicy(presentation.instancePolicy)
                : DesktopLaunchPresentation.forMode(DesktopLaunchMode.FULLSCREEN)
                        .withInstancePolicy(presentation.instancePolicy);
        if (!target.desktop) OrdinaryActivityLaunch.requirePresentation(selected);
        return request.withPresentation(selected);
    }

    private ApplicationEntryLauncher() { }
}
