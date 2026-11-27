package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;

import java.io.IOException;

/** UI launch policy: local Android tasks or exact privileged placement. */
final class InteractiveActivityLaunch {
    private InteractiveActivityLaunch() { }

    enum OwnTaskResult { SHOWN, MISSING, NEEDS_PLACEMENT }

    static boolean canLaunchLocally(Context context, int displayId) {
        return context instanceof Activity activity && !activity.isFinishing() && !activity.isDestroyed()
                && displayId >= 0 && activity.getDisplay() != null
                && !DesktopRuntimeBridge.hasWorkspaces()
                && (!ShellAccess.isReady() || displayId == 0 && activity.getDisplay().getDisplayId() == 0);
    }

    static boolean canLaunchLocally(Context context, int displayId, DesktopLaunchPresentation presentation) {
        return presentation.mode != DesktopLaunchMode.WINDOWED
                && (presentation.mode == DesktopLaunchMode.AUTO || !ShellAccess.isReady())
                && canLaunchLocally(context, displayId);
    }

    static boolean canLaunchLocally(Context context, Intent intent, int displayId,
            DesktopLaunchPresentation presentation) {
        if (canLaunchLocally(context, displayId, presentation)) return true;
        // A fresh own task cannot steal a window from Desktop. The phone's
        // recovery tools must not depend on another display's task topology.
        final int freshTask = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;
        return presentation.mode == DesktopLaunchMode.AUTO && presentation.preferredTaskId == -1
                && isPhoneActivity(context, displayId)
                && intent.getComponent() != null
                && context.getPackageName().equals(intent.getComponent().getPackageName())
                && BuiltInDesktopAppCatalog.findComponent(intent.getComponent().getClassName()) != null
                && (intent.getFlags() & freshTask) == freshTask;
    }

    private static boolean isPhoneActivity(Context context, int displayId) {
        return displayId == 0 && context instanceof Activity activity
                && !activity.isFinishing() && !activity.isDestroyed()
                && activity.getDisplay() != null && activity.getDisplay().getDisplayId() == 0;
    }

    static void requireDestination(Context context, int displayId, String uniqueId) throws IOException {
        // Preserve the phone-only path even if the display catalog is unavailable.
        if (uniqueId == null && isPhoneActivity(context, displayId)) return;
        DesktopDisplayCatalog.require(displayId, uniqueId);
    }

    static void launch(Context context, Intent intent,
            AndroidLaunchSpec.Delivery delivery, int displayId) throws IOException {
        launch(context, intent, delivery, displayId, DesktopLaunchPresentation.automatic());
    }

    static void launch(Context context, Intent intent, AndroidLaunchSpec.Delivery delivery,
            int displayId, DesktopLaunchPresentation presentation) throws IOException {
        OrdinaryActivityLaunch.requirePresentation(presentation);
        if (canLaunchLocally(context, intent, displayId, presentation)) {
            launchLocally(context, intent, displayId, presentation);
        } else {
            OrdinaryActivityLaunch.launch(context, intent, delivery, displayId, presentation);
        }
    }

    static void launchLocally(Context context, Intent intent, int displayId,
            DesktopLaunchPresentation presentation) throws IOException {
        if (!canLaunchLocally(context, intent, displayId, presentation)) {
            throw new IOException("Local Activity placement is no longer available");
        }
        requirePublicLaunch(context, intent, displayId);
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(displayId);
        try { context.startActivity(intent, options.toBundle()); }
        catch (SecurityException denied) { throw new DisplayActivityDeniedException(denied); }
    }

    private static void requirePublicLaunch(Context context, Intent intent, int displayId) throws IOException {
        if (displayId != 0) DesktopDisplayCatalog.require(displayId, null);
        if (displayId != 0 && !context.getPackageManager().hasSystemFeature(
                android.content.pm.PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) {
            throw new DisplayActivityDeniedException("Android does not support Activity launches on secondary displays");
        }
        final ActivityManager manager = context.getSystemService(ActivityManager.class);
        if (manager == null) throw new IOException("Android ActivityManager unavailable");
        if (!manager.isActivityStartAllowedOnDisplay(context, displayId, intent)) {
            throw new DisplayActivityDeniedException("Android does not allow this application on display " + displayId);
        }
    }

    static OwnTaskResult showOwnTask(Context context, int taskId, int displayId,
            DesktopLaunchPresentation presentation) {
        if (!canLaunchLocally(context, displayId, presentation)) return OwnTaskResult.NEEDS_PLACEMENT;
        final ActivityManager manager = context.getSystemService(ActivityManager.class);
        if (manager == null) return OwnTaskResult.NEEDS_PLACEMENT;
        for (final ActivityManager.AppTask task : manager.getAppTasks()) {
            final ActivityManager.RecentTaskInfo info = task.getTaskInfo();
            if (info.taskId != taskId) continue;
            if (!BuiltInWindowRegistry.isTaskOnDisplay(taskId, displayId)) return OwnTaskResult.NEEDS_PLACEMENT;
            task.moveToFront();
            return OwnTaskResult.SHOWN;
        }
        return OwnTaskResult.MISSING;
    }
}
