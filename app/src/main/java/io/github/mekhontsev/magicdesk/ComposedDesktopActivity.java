package io.github.mekhontsev.magicdesk;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.util.HashMap;
import java.util.Map;

/** An ordinary fullscreen task hosts the complete shell. No HOME lease, organizer or global input filter. */
public final class ComposedDesktopActivity extends DesktopShellActivity implements HostedKeyboardShortcuts.Host {
    static final String OUTPUT = "magicdesk.composed.output";
    private static final String REQUEST = "magicdesk.composed.request";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Integer, Opening> pending = new HashMap<>();
    private DisplayConnections.Watch connection;
    long selfTestRunId() { return getIntent().getLongExtra(DiagnosticsActivity.EXTRA_SELF_TEST_RUN_ID, 0); }

    private record Opening(int display, String token, BuiltInWindowLauncher.Callback callback) implements Runnable {
        void finish(Throwable error) {
            if (!pending.remove(display, this)) return;
            MAIN.removeCallbacks(this);
            if (callback != null) callback.onComplete(error);
        }

        @Override public void run() { finish(new IllegalStateException("Desktop did not open")); }
    }

    static void show(Context context, Intent intent, AppLaunchTarget app, DesktopDisplayInfo display,
            DesktopLaunchPresentation presentation, BuiltInWindowLauncher.Callback callback) {
        MAIN.post(() -> {
            var current = BuiltInWindowRegistry.composed(display.id, display.uniqueId);
            if (current != null) {
                try {
                    if (!AndroidAppTasks.raise(AndroidAppTasks.find(current.getSystemService(ActivityManager.class),
                            current.getTaskId()))) throw new IllegalStateException("Desktop has closed");
                    BuiltInWindowLauncher.complete(context, callback, null);
                } catch (RuntimeException error) { BuiltInWindowLauncher.complete(context, callback, error); }
                return;
            }
            var opening = new Opening(display.id, java.util.UUID.randomUUID().toString(), callback);
            if (pending.putIfAbsent(display.id, opening) != null) {
                BuiltInWindowLauncher.complete(context, callback, new IllegalStateException("Desktop is opening"));
                return;
            }
            // EVENT_WAIT: only the requested shell can acknowledge startup; never attach a viewer on timeout.
            MAIN.postDelayed(opening, 15000);
            var launch = new Intent(intent).putExtra(OUTPUT, display).putExtra(REQUEST, opening.token);
            BuiltInWindowLauncher.launch(context, launch, app, ToolLaunchTarget.display(display.id), display.uniqueId,
                    presentation, error -> { if (error != null) opening.finish(error); });
        });
    }

    @Override void initializeHost(Bundle state) {
        DesktopDisplayInfo output = getIntent().getParcelableExtra(OUTPUT);
        Opening opening = output == null ? null : pending.get(output.id);
        if (opening != null && !opening.token.equals(getIntent().getStringExtra(REQUEST))) opening = null;
        if (output == null || (state == null && opening == null) || (!output.canHostDesktop && !output.requiresPortableDesktop)
                || output.id != getCurrentDisplayId() || !ShellAccess.isReady()
                || selfTestRunId() != 0 && !DesktopSelfTestRunState.runningWindowed(selfTestRunId())
                || DesktopRuntimeBridge.hasWorkspace(output.id)
                || BuiltInWindowRegistry.composed(output.id, output.uniqueId) != null) {
            finishAndRemoveTask();
            if (opening != null) opening.finish(new IllegalStateException("Desktop output unavailable"));
            return;
        }
        connection = DisplayConnections.watch(output.id, this::finishAndRemoveTask);
        initializeLocalShell(state, output, selfTestRunId() == 0 ? DesktopSessionPolicy.USER
                : DesktopSessionPolicy.ISOLATED_SELF_TEST);
        BuiltInWindowRegistry.register(this);
        DesktopAutomationEventJournal.record("desktop", "opened", true, "display=" + output.id);
        if (opening != null) opening.finish(null);
        ControlActivity.refreshPanel();
    }

    @Override protected void onDestroy() {
        if (connection != null) {
            connection.close();
            BuiltInWindowRegistry.unregister(this);
            if (selfTestRunId() != 0) DesktopSelfTestRunState.noteWindowedClosed(selfTestRunId(), getCurrentDisplayId());
            DesktopAutomationEventJournal.record("desktop", "closed", true, "display=" + getCurrentDisplayId());
            ControlActivity.refreshPanel();
        }
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        verifyOutput();
    }

    @Override protected void onResume() {
        super.onResume();
        verifyOutput();
    }

    private void verifyOutput() {
        if (composedWindows() != null && (getDisplay() == null || getCurrentDisplayId() != composedWindows().output.id))
            finishAndRemoveTask();
    }

    @Override public boolean acceptsHostedShortcuts() {
        return composedWindows() != null && hasWindowFocus() && acceptsWorkspaceKeys();
    }

    @Override public HostedKeyboardShortcuts.Target keyboardShortcuts() {
        return composedWindows().keyboardShortcuts();
    }

    @Override void loadWorkspaceTasks(int displayId, TaskRepository.SnapshotCallback callback) {
        callback.onLoaded(getTaskSnapshot());
    }
    @Override TaskRepository.Snapshot setTaskSnapshot(TaskRepository.Snapshot snapshot) {
        return getTaskSnapshot();
    }

    @Override void closeDesktop() { composedWindows().requestClose(); }
    @Override void toggleDesktopWorkspace() { composedWindows().showDesktop(); }
    @Override void focusTask(AppItem app, TaskRepository.TaskEntry task) { composedWindows().focus(task, false); }
    @Override void toggleTaskbarTask(AppItem app, TaskRepository.TaskEntry task) {
        if (task == null) launchDefault(app);
        else composedWindows().focus(task, true);
    }
    @Override void backToTask(TaskRepository.TaskEntry task) { composedWindows().back(task); }
    @Override void openTaskFullscreen(AppItem app, TaskRepository.TaskEntry task) {
        arrangeTask(task, DesktopWindowAction.FULLSCREEN);
    }
    @Override void closeTask(AppItem app, TaskRepository.TaskEntry task) {
        arrangeTask(task, DesktopWindowAction.CLOSE);
    }
    @Override void arrangeTask(TaskRepository.TaskEntry task, DesktopWindowAction action) {
        composedWindows().apply(task, action);
    }
    @Override int getOtherDisplayId(TaskRepository.TaskEntry task) { return -1; }

    @Override void launchInternalWindow(Intent intent, AppLaunchTarget target, String label) {
        composedWindows().openBuiltIn(intent, label, DesktopLaunchPresentation.automatic(), null);
    }

    @Override void launchResolvedAndroidIntent(AppItem app, String label, Intent intent, AppLaunchTarget target,
            DesktopLaunchPresentation presentation, AndroidLaunchSpec.Delivery delivery,
            DesktopActivityLaunchResult.Completion completion) {
        if (intent.getComponent() != null && getPackageName().equals(intent.getComponent().getPackageName())) {
            composedWindows().openBuiltIn(intent, label, presentation, completion);
        } else {
            // An arbitrary Intent cannot be reduced to the component's launcher action.
            composedWindows().unavailable(label, completion);
        }
    }

    @Override void launchResolvedPendingActivity(AppItem app, String name, android.app.PendingIntent pending,
            AppLaunchTarget target, DesktopLaunchPresentation presentation,
            DesktopActivityLaunchResult.Completion completion) {
        composedWindows().unavailable(name, completion);
    }

    @Override void launchForPresentation(AppItem app, DesktopLaunchPresentation presentation,
            Runnable prepared, DesktopActivityLaunchResult.Completion completion) {
        composedWindows().open(app, null, presentation, prepared, completion);
    }
    @Override void launchDefault(AppItem app) {
        launchForPresentation(app, DesktopLaunchPresentation.automatic(), null, null);
    }
    @Override void launchWindowed(AppItem app) {
        launchForPresentation(app, DesktopLaunchPresentation.forMode(DesktopLaunchMode.WINDOWED), null, null);
    }
    @Override void launchFloating(AppItem app) { launchWindowed(app); }
    @Override void launchNewWindow(AppItem app) {
        launchForPresentation(app, DesktopLaunchPresentation.automatic()
                .withInstancePolicy(DesktopTaskInstancePolicy.CREATE_NEW), null, null);
    }
    @Override void launchFullscreen(AppItem app) {
        launchForPresentation(app, DesktopLaunchPresentation.forMode(DesktopLaunchMode.FULLSCREEN), null, null);
    }
    @Override void launchShortcut(AppItem app, AppShortcutAction shortcut, DesktopLaunchMode mode,
            DesktopActivityLaunchResult.Completion completion) {
        composedWindows().unavailable(app.label, completion);
    }
}
