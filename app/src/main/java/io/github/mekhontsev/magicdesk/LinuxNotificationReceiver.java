package io.github.mekhontsev.magicdesk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Dismissals of Linux notifications; it never starts an Activity. */
public final class LinuxNotificationReceiver extends BroadcastReceiver {
    @Override public void onReceive(final Context context, final Intent intent) {
        if (LinuxNotifications.ACTION_DISMISS.equals(intent.getAction())) LinuxNotifications.dismissed(intent);
    }
}
