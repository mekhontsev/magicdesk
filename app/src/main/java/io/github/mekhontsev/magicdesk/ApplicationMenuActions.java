package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.AlertDialog;

import org.json.JSONObject;

import java.util.function.Consumer;

/** Package management actions shared by the independent Apps and Desktop menus. */
final class ApplicationMenuActions {
    private ApplicationMenuActions() {}

    static void openInfo(Activity host, AppIdentity app, int displayId, Consumer<String> onError) {
        try {
            AppProfile.requireCurrent(host, app);
            if (!DesktopRuntimeBridge.hasWorkspace(displayId)) {
                host.startActivity(AndroidDesktopActionCatalog.appDetailsIntent(app));
                return;
            }
            AndroidDesktopActionDispatcher.dispatch(host, AndroidDesktopActionCatalog.create("app-details",
                    new JSONObject().put("appIdentity", app.persistentKey())
                            .put("mode", "windowed").put("instance", "new"), "app-context-menu"),
                    displayId, result -> { if (!result.success) onError.accept(result.message); });
        } catch (org.json.JSONException | RuntimeException error) {
            onError.accept(ShellAccess.usefulMessage(error));
        }
    }

    record Stop(AppItem app, TaskRepository.TaskEntry task, BuiltInWindowRegistry.ForceCloseAction hosted) {
        static Stop forEntry(AppItem app, TaskRepository.TaskEntry task) {
            final var hosted = BuiltInWindowRegistry.forceCloseAction(task);
            return hosted == null && BuildConfig.APPLICATION_ID.equals(app.packageName)
                    ? null : new Stop(app, task, hosted);
        }

        int label() { return hosted == null ? R.string.action_force_stop : hosted.label(); }
        boolean enabled() { return hosted != null || ShellAccess.isReady(); }

        AlertDialog confirmation(Activity owner, Runnable confirmed) {
            return UiDialogs.builder(owner)
                    .setTitle(hosted == null ? R.string.force_stop_title : hosted.label())
                    .setMessage(hosted == null ? owner.getString(R.string.force_stop_message, app.label) : hosted.warning())
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(label(), (dialog, which) -> confirmed.run())
                    .create();
        }

        void execute(TaskRepository.ActionCallback callback) {
            if (task != null) MagicDeskRuntime.forceStopTaskApplication(task, callback);
            else MagicDeskRuntime.forceStopApplication(app.identity, callback);
        }
    }
}
