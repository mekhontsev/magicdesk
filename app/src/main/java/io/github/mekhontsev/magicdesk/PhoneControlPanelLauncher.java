package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.view.Display;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class PhoneControlPanelLauncher {
    private static final String TAG = "MagicDeskPhonePanel";
    private static final String AM = "/system/bin/am";
    private static final ExecutorService EXECUTOR =
            Executors.newSingleThreadExecutor(runnable -> {
                final Thread thread =
                        new Thread(runnable, "MagicDeskPhonePanel");
                thread.setDaemon(true);
                return thread;
            });

    private PhoneControlPanelLauncher() {
    }

    static void open(final Activity source) {
        final Display display = source.getDisplay();
        final boolean crossDisplay = display != null
                && display.getDisplayId() != Display.DEFAULT_DISPLAY;
        final Context context = source.getApplicationContext();
        if (crossDisplay && ShellAccess.isReady()) {
            if (!reuseExistingTask(context)) openOnPhoneWithShellAsync(context);
            return;
        }
        openWithAndroidApi(context);
    }

    static String createLaunchCommand(
            final String packageName,
            final String className, final int userId) {
        if (userId < 0) throw new IllegalArgumentException("phone panel user is required");
        final String componentClass = className.startsWith(packageName + ".")
                ? className.substring(packageName.length()) : className;
        return AM + " start --user " + userId + " --display "
                + Display.DEFAULT_DISPLAY
                + " --activity-clear-top --activity-single-top -n "
                + packageName + "/" + componentClass;
    }

    static boolean openOnPhoneWithShell() {
        final String packageName =
                MagicDeskApplication.applicationContext().getPackageName();
        try {
            final String command = createLaunchCommand(
                    packageName, ControlActivity.class.getName(), FrameworkUserApi.processUserId());
            final String output = ShellAccess.run(command);
            if (commandFailed(output)) {
                throw new IOException(output.trim());
            }
            return true;
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "phone panel shell launch failed", error);
            CompatibilityDiagnostics.record(
                    "DISPLAY-MODE-003",
                    "Could not open the MagicDesk phone control panel",
                    "shell=" + ShellAccess.statusLabel(),
                    error);
            return false;
        }
    }

    static void openOnPhoneWithShellAsync() {
        openOnPhoneWithShellAsync(
                MagicDeskApplication.applicationContext());
    }

    private static void openOnPhoneWithShellAsync(final Context context) {
        EXECUTOR.execute(() -> {
            if (!openOnPhoneWithShell()) {
                context.getMainExecutor().execute(
                        () -> openWithAndroidApi(context));
            }
        });
    }

    static boolean commandFailed(final String output) {
        if (output == null) {
            return false;
        }
        return output.contains("Error:")
                || output.contains("Permission Denial")
                || output.contains("Exception");
    }

    static boolean openWithAndroidApi(final Context context) {
        if (reuseExistingTask(context)) {
            return true;
        }
        try {
            final ActivityOptions options = ActivityOptions.makeBasic();
            options.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
            final Intent intent = ControlActivity.createLaunchIntent(context);
            context.startActivity(intent, options.toBundle());
            return true;
        } catch (RuntimeException error) {
            Log.w(TAG, "phone panel Android launch failed", error);
            CompatibilityDiagnostics.record(
                    "DISPLAY-MODE-003",
                    "Could not open the MagicDesk phone control panel",
                    "android activity launch failed",
                    error);
            return false;
        }
    }

    private static boolean reuseExistingTask(final Context context) {
        try {
            return moveExistingTaskToFront(context);
        } catch (RuntimeException error) {
            Log.d(TAG, "could not reuse existing phone panel task", error);
            return false;
        }
    }

    private static boolean moveExistingTaskToFront(final Context context) {
        final ActivityManager activityManager =
                context.getSystemService(ActivityManager.class);
        if (activityManager == null) {
            return false;
        }
        final ComponentName controlPanel =
                new ComponentName(context, ControlActivity.class);
        final List<ActivityManager.AppTask> misplacedTasks =
                new ArrayList<>();
        for (final ActivityManager.AppTask task
                : activityManager.getAppTasks()) {
            final ActivityManager.RecentTaskInfo info = AndroidAppTasks.info(task);
            if (info == null || !isTaskFor(info, controlPanel)) {
                continue;
            }
            final int displayId = HiddenTaskApi.getTaskDisplayId(info);
            if (displayId < 0) continue; // Unobserved, not evidence that a task is misplaced.
            if (!isPhoneDisplay(displayId)) {
                misplacedTasks.add(task);
                continue;
            }
            if (AndroidAppTasks.raise(task)) return true;
        }
        // ControlActivity has a dedicated task affinity and is intended to
        // exist only on the phone. Remove stale cross-display instances so
        // the following explicit display-0 launch cannot reuse one of them.
        for (final ActivityManager.AppTask task : misplacedTasks) {
            try {
                var latest = AndroidAppTasks.info(task);
                if (latest == null || !isTaskFor(latest, controlPanel)) continue;
                int display = HiddenTaskApi.getTaskDisplayId(latest);
                if (display < 0) continue;
                if (isPhoneDisplay(display)) {
                    if (AndroidAppTasks.raise(task)) return true;
                } else {
                    AndroidAppTasks.remove(task);
                }
            } catch (RuntimeException error) {
                Log.d(TAG, "could not remove misplaced phone panel task",
                        error);
            }
        }
        return false;
    }

    static boolean isPhoneDisplay(final int displayId) {
        return displayId == Display.DEFAULT_DISPLAY;
    }

    private static boolean isTaskFor(
            final ActivityManager.RecentTaskInfo info,
            final ComponentName component) {
        if (component.equals(info.baseActivity)
                || component.equals(info.topActivity)) {
            return true;
        }
        return info.baseIntent != null
                && component.equals(info.baseIntent.getComponent());
    }
}
