package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Intent;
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
        launch(activity, app, DesktopRuntimeBridge.resolveToolTarget("auto", displayId), uniqueId, presentation,
                canLaunch, onStarted, onFailure);
    }

    static void launch(Activity activity, AppItem app, ToolLaunchTarget target, String uniqueId,
            DesktopLaunchPresentation presentation, BooleanSupplier canLaunch,
            Runnable onStarted, Consumer<Throwable> onFailure) {
        if (app.hosted()) {
            // A hosted application starts from its recipe; its generic host Activity shows nothing.
            if (app.recipe == null) {
                onFailure.accept(new IllegalStateException("This application window has closed"));
                return;
            }
            StartEntryLauncher.open(activity, StartMenuEntry.recent(app.recipe, java.util.List.of()),
                    new StartDisplaySelector.Target(target.displayId, uniqueId, target.desktop ? "desktop" : "auto"),
                    presentation, canLaunch, onStarted, onFailure);
            return;
        }
        TaskCommandQueue.execute(() -> {
            try {
                final boolean local = AppProfile.current(activity).serialNumber == app.profile.serialNumber;
                if (local) RuntimeCapabilities.current(activity).require(activity,
                        BuiltInDesktopAppCatalog.requiredService(app.launchTarget));
                InteractiveActivityLaunch.requireDestination(activity, target.displayId, uniqueId);
                target.requireCurrent(DesktopRuntimeBridge::hasWorkspace);
                if (!canLaunch.getAsBoolean()) { return; }
                if (!local) {
                    WorkProfileLauncher.start(activity, app, target.displayId, presentation);
                } else if (target.desktop) {
                    activity.runOnUiThread(() -> {
                        if (!canLaunch.getAsBoolean()) return;
                        DesktopRuntimeBridge.launchApplication(app.identity, app.launchTarget, presentation, target.displayId,
                                result -> activity.runOnUiThread(() -> {
                                    if (!canLaunch.getAsBoolean()) return;
                                    if (result.succeeded()) onStarted.run();
                                    else onFailure.accept(new IllegalStateException(result.error));
                                }));
                    });
                    return;
                } else {
                    OrdinaryActivityLaunch.requirePresentation(presentation);
                    final Intent source = app.launchTarget.resolve(activity.getPackageManager());
                    if (source == null) { throw new IllegalStateException("launcher activity is unavailable"); }
                    final Intent intent = presentation.instancePolicy.applyTo(activity.getPackageManager(), source);
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    InteractiveActivityLaunch.launch(activity, intent,
                            AndroidLaunchSpec.Delivery.SHELL_INTENT, target.displayId, presentation);
                    RecentApplications.recordApp(activity, app, RecentLaunchScope.of(target));
                }
                activity.runOnUiThread(() -> { if (canLaunch.getAsBoolean()) { onStarted.run(); } });
            } catch (java.io.IOException | RuntimeException error) {
                activity.runOnUiThread(() -> { if (canLaunch.getAsBoolean()) { onFailure.accept(error); } });
            }
        });
    }

}
