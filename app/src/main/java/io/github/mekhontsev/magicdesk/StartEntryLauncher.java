package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Intent;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Adapts Start entries to shared launch services, using a captured destination. */
final class StartEntryLauncher {
    private StartEntryLauncher() { }

    static void showFailure(Activity activity, StartMenuEntry entry, Throwable error) {
        if (error instanceof DesktopActivityLaunchResult.Failure failure && !failure.localDetail.isBlank()) {
            DesktopDialogPresenter.Factory dialog = host -> UiDialogs.builder(host)
                    .setTitle(entry.label)
                    .setMessage(failure.getMessage() + "\n\n" + failure.localDetail)
                    .setPositiveButton(android.R.string.ok, null).create();
            if (activity instanceof DesktopShellActivity desktop) desktop.showDesktopDialog(dialog);
            else dialog.create(activity).show();
            return;
        }
        android.widget.Toast.makeText(activity, ShellAccess.usefulMessage(error), android.widget.Toast.LENGTH_LONG).show();
    }

    static void open(Activity activity, StartMenuEntry entry, StartDisplaySelector.Target destination,
            DesktopLaunchPresentation presentation, BooleanSupplier alive,
            Runnable started, Consumer<Throwable> failed) {
        try {
            if (entry.recent != null) RecentApplications.requireEnvironment(activity, entry.recent);
            if (entry.task != null) {
                ApplicationTaskPlacement.place(entry.task, placement(destination), destination.uniqueId(),
                        presentation.withInstancePolicy(DesktopTaskInstancePolicy.REUSE_EXISTING),
                        result -> activity.runOnUiThread(() -> {
                            if (!alive.getAsBoolean()) { return; }
                            if (result.success) { started.run(); }
                            else { failed.accept(new IllegalStateException(result.message)); }
                        }));
            } else if (entry.app != null && entry.recent == null) {
                DisplayAppLauncher.launch(activity, entry.app, placement(destination), destination.uniqueId(),
                        presentation, alive, started, failed);
            } else if (entry.kind == StartMenuEntry.Kind.TERMINALS) {
                TerminalSessionsDialog.show(activity, placement(destination), destination.uniqueId(), presentation);
                started.run();
            } else if (entry.desktopApplication != null) {
                if (entry.recent != null && GuestSessionPreferences.guestPath(entry.desktopApplication.desktopFilePath)) {
                    TaskCommandQueue.execute(() -> {
                        try {
                            var current = DesktopEntrySource.find(ApplicationCatalog.loadGuest(activity, false), entry.desktopApplication.desktopFilePath);
                            activity.runOnUiThread(() -> {
                                if (alive.getAsBoolean()) open(activity, StartMenuEntry.desktopApplication(current),
                                        destination, presentation, alive, started, failed);
                            });
                        } catch (Exception error) { activity.runOnUiThread(() -> { if (alive.getAsBoolean()) failed.accept(error); }); }
                    });
                    return;
                }
                final DesktopLaunchRequest request = DesktopLaunchRequest.from(entry.desktopApplication.configured(activity),
                        DesktopLaunchArguments.empty(), entry.desktopApplication.desktopFilePath);
                var target = placement(destination);
                launch(activity, ApplicationEntryLauncher.present(request, target, presentation),
                        target, destination.uniqueId(), alive, started, failed);
            } else {
                final Intent intent;
                if (entry.file != null) {
                    intent = entry.file.directory
                            ? FileManagerActivity.createIntent(activity, entry.file.absolutePath)
                            : FileManagerActivity.createRevealIntent(activity, entry.file);
                } else if (entry.builtIn != null) {
                    intent = entry.builtIn.launchTarget.resolve(activity.getPackageManager());
                } else { throw new IllegalArgumentException("Start item is not an application"); }
                ToolApplications.open(activity, intent, placement(destination), destination.uniqueId(), presentation, error -> {
                    if (!alive.getAsBoolean()) { return; }
                    if (error == null) { started.run(); } else { failed.accept(error); }
                });
            }
        } catch (RuntimeException error) { failed.accept(error); }
    }

    static ToolLaunchTarget placement(StartDisplaySelector.Target destination) {
        return DesktopEngine.resolveToolTarget(destination.placement(), destination.displayId());
    }

    static void request(Activity activity, DesktopLaunchRequest request, StartDisplaySelector.Target destination,
            BooleanSupplier alive, Runnable started, Consumer<Throwable> failed) {
        launch(activity, request, placement(destination), destination.uniqueId(), alive, started, failed);
    }

    private static void launch(Activity activity, DesktopLaunchRequest request, ToolLaunchTarget target,
            String uniqueId, BooleanSupplier alive, Runnable started, Consumer<Throwable> failed) {
        ApplicationEntryLauncher.launch(activity, request, target, uniqueId, alive,
                error -> { if (error == null) started.run(); else failed.accept(error); });
    }
}
