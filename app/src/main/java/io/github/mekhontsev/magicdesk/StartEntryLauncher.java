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
                if (local(activity, destination)) {
                    ((ComposedDesktopActivity) activity).launchForPresentation(entry.app, presentation, null,
                            completion(alive, started, failed));
                } else {
                    DisplayAppLauncher.launch(activity, entry.app, placement(destination), destination.uniqueId(),
                            presentation, alive, started, failed);
                }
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
                var selected = local(activity, destination)
                        ? request.withPresentation(presentation.mode == DesktopLaunchMode.AUTO
                                ? request.presentation.withInstancePolicy(presentation.instancePolicy) : presentation)
                        : ApplicationEntryLauncher.present(request, placement(destination), presentation);
                request(activity, selected,
                        destination, alive, started, failed);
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

    private static boolean local(Activity activity, StartDisplaySelector.Target destination) {
        return activity instanceof ComposedDesktopActivity host && host.getCurrentDisplayId() == destination.displayId()
                && "auto".equals(destination.placement());
    }

    private static DesktopActivityLaunchResult.Completion completion(BooleanSupplier alive, Runnable started,
            Consumer<Throwable> failed) {
        return result -> {
            if (!alive.getAsBoolean()) return;
            if (result.succeeded()) started.run();
            else failed.accept(result.asException());
        };
    }

    static ToolLaunchTarget placement(StartDisplaySelector.Target destination) {
        return DesktopRuntimeBridge.resolveToolTarget(destination.placement(), destination.displayId());
    }

    static void request(Activity activity, DesktopLaunchRequest request, StartDisplaySelector.Target destination,
            BooleanSupplier alive, Runnable started, Consumer<Throwable> failed) {
        if (local(activity, destination)) {
            ((ComposedDesktopActivity) activity).launchEntry(request, completion(alive, started, failed));
            return;
        }
        ApplicationEntryLauncher.launch(activity, request, placement(destination), destination.uniqueId(), alive,
                error -> { if (error == null) started.run(); else failed.accept(error); });
    }
}
