package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import java.util.function.Supplier;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Application launch policy is independent of the role of the Start host. */
final class DisplayAppLauncher {
    private DisplayAppLauncher() { }

    static void launch(Activity activity, AppItem app, int displayId, String uniqueId,
            BooleanSupplier canLaunch, Runnable onStarted, Consumer<Throwable> onFailure) {
        launch(activity, app, displayId, uniqueId, DesktopLaunchPresentation.automatic(),
                canLaunch, onStarted, onFailure);
    }

    static void launch(Activity activity, AppItem app, int displayId, String uniqueId,
            DesktopLaunchPresentation presentation, BooleanSupplier canLaunch,
            Runnable onStarted, Consumer<Throwable> onFailure) {
        launch(activity, app, DesktopEngine.resolveToolTarget("auto", displayId), uniqueId, presentation,
                canLaunch, onStarted, onFailure);
    }

    static void launch(Activity activity, AppItem app, ToolLaunchTarget target, String uniqueId,
            DesktopLaunchPresentation presentation, BooleanSupplier canLaunch,
            Runnable onStarted, Consumer<Throwable> onFailure) {
        launch(activity, () -> app, target, uniqueId, presentation, canLaunch, onStarted, onFailure);
    }

    static void launch(Context context, AppReference reference, DesktopDisplayInfo output,
            BooleanSupplier canLaunch, Consumer<Throwable> complete) {
        launch(context, () -> {
            AppProfile.requireCurrent(context, reference.application);
            return new LauncherAppRepository(context).findOrLoad(
                    java.util.List.of(), reference.application, reference.launchTarget(), false);
        }, DesktopEngine.resolveToolTarget("auto", output.id), output.uniqueId,
                DesktopLaunchPresentation.automatic(), canLaunch, () -> complete.accept(null), complete);
    }

    private static void launch(Context context, Supplier<AppItem> sourceApp, ToolLaunchTarget target, String uniqueId,
            DesktopLaunchPresentation presentation, BooleanSupplier canLaunch,
            Runnable onStarted, Consumer<Throwable> onFailure) {
        TaskCommandQueue.execute(() -> {
            try {
                AppItem app = sourceApp.get();
                if (app == null) throw new IllegalStateException("Launcher application is unavailable");
                final boolean local = AppProfile.current(context).serialNumber == app.profile.serialNumber;
                if (local) RuntimeCapabilities.current(context).require(context,
                        BuiltInDesktopAppCatalog.requiredService(app.launchTarget));
                InteractiveActivityLaunch.requireDestination(context, target.displayId, uniqueId);
                target.requireCurrent(DesktopEngine::has);
                if (!canLaunch.getAsBoolean()) { return; }
                if (!local) {
                    if (target.desktop && BuiltInWindowRegistry.composed(target.displayId, uniqueId) != null)
                        throw new IllegalStateException("Windowed desktop requires an app from the current profile");
                    WorkProfileLauncher.start(context, app, target.displayId, presentation);
                } else if (target.desktop) {
                    context.getMainExecutor().execute(() -> {
                        if (!canLaunch.getAsBoolean()) return;
                        DesktopRuntimeBridge.launchApplication(app.identity, app.launchTarget, presentation, target.displayId,
                                result -> context.getMainExecutor().execute(() -> {
                                    if (!canLaunch.getAsBoolean()) return;
                                    if (result.succeeded()) onStarted.run();
                                    else onFailure.accept(result.asException());
                                }));
                    });
                    return;
                } else {
                    OrdinaryActivityLaunch.requirePresentation(presentation);
                    final Intent source = app.launchTarget.resolve(context.getPackageManager());
                    if (source == null) { throw new IllegalStateException("launcher activity is unavailable"); }
                    final Intent intent = presentation.instancePolicy.applyTo(context.getPackageManager(), source);
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    InteractiveActivityLaunch.launch(context, intent,
                            AndroidLaunchSpec.Delivery.SHELL_INTENT, target.displayId, presentation);
                    RecentApplications.recordApp(context, app, RecentLaunchScope.of(target));
                }
                context.getMainExecutor().execute(() -> { if (canLaunch.getAsBoolean()) { onStarted.run(); } });
            } catch (java.io.IOException | RuntimeException error) {
                context.getMainExecutor().execute(() -> { if (canLaunch.getAsBoolean()) { onFailure.accept(error); } });
            }
        });
    }

}
