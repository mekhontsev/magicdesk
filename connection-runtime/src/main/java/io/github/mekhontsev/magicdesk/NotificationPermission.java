package io.github.mekhontsev.magicdesk;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;

/** Whether startup should wait for a runtime permission result. */
public final class NotificationPermission {
    private NotificationPermission() { }

    public static boolean requestIfNeeded(Activity activity, int request) {
        if (Build.VERSION.SDK_INT < 33 || activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) return false;
        activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, request);
        return true;
    }
}
