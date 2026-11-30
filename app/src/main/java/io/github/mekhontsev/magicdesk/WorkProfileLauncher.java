package io.github.mekhontsev.magicdesk;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.LauncherApps;
import android.os.Build;
import android.os.UserHandle;
import android.os.UserManager;

/** Only Android's profile-aware launcher service may open another user's application. */
final class WorkProfileLauncher {
    private WorkProfileLauncher() { }

    static AppProfile available(Context context, LauncherApps launcher, UserHandle user) {
        final var users = context.getSystemService(UserManager.class);
        if (users.isQuietModeEnabled(user)) return null;
        if (Build.VERSION.SDK_INT >= 35) {
            final var info = launcher.getLauncherUserInfo(user);
            if (info == null || !UserManager.USER_TYPE_PROFILE_MANAGED.equals(info.getUserType())) return null;
        }
        final long serial = users.getSerialNumberForUser(user);
        return serial < 0 ? null : new AppProfile(FrameworkUserApi.userId(user), serial);
    }

    static void start(Context context, AppItem app, int displayId, DesktopLaunchPresentation presentation) {
        if (presentation.mode != DesktopLaunchMode.AUTO || presentation.instancePolicy != DesktopTaskInstancePolicy.REUSE_EXISTING
                || presentation.preferredTaskId != -1)
            throw new IllegalArgumentException("Choose Auto to launch an application in another profile");
        final var launcher = context.getSystemService(LauncherApps.class);
        for (UserHandle user : launcher.getProfiles()) {
            if (!app.profile.owns(FrameworkUserApi.userId(user))) continue;
            final var profile = available(context, launcher, user);
            if (profile == null || profile.serialNumber != app.profile.serialNumber) break;
            final var component = new ComponentName(app.packageName, app.launchTarget.activityClassName);
            launcher.startMainActivity(component, user, null, ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle());
            return;
        }
        throw new IllegalStateException("Application profile is unavailable");
    }
}
