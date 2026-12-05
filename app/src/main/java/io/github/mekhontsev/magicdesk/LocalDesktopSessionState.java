package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;

final class LocalDesktopSessionState {
    private static final String PREFERENCES =
            "magicdesk_local_desktop_session";
    private static final String CLEANUP_PENDING = "cleanup_pending";
    private static final String RECOVER_PHONE_TASKS = "recover_phone_tasks";

    private LocalDesktopSessionState() {
    }

    @SuppressLint("ApplySharedPref")
    static synchronized void markCleanupPending(final Context context, final boolean recoverPhoneTasks)
            throws IOException {
        final SharedPreferences prefs = preferences(context);
        final boolean pending = prefs.getBoolean(CLEANUP_PENDING, false);
        final boolean recover = prefs.getBoolean(RECOVER_PHONE_TASKS, false);
        if (prefs.edit()
                .putBoolean(CLEANUP_PENDING, true)
                .putBoolean(RECOVER_PHONE_TASKS, recoverPhoneTasks)
                .commit()) return;
        // Android updates its in-process map even when the disk write fails.
        final SharedPreferences.Editor restore = prefs.edit();
        if (pending) restore.putBoolean(CLEANUP_PENDING, true).putBoolean(RECOVER_PHONE_TASKS, recover);
        else restore.remove(CLEANUP_PENDING).remove(RECOVER_PHONE_TASKS);
        restore.apply();
        throw new IOException("Could not save the phone Desktop recovery record");
    }

    static synchronized boolean requiresTaskRecovery(final Context context) {
        return preferences(context).getBoolean(RECOVER_PHONE_TASKS, false);
    }

    static synchronized boolean isCleanupPending(final Context context) {
        return preferences(context).getBoolean(CLEANUP_PENDING, false);
    }

    static synchronized void clearCleanupPending(final Context context) {
        preferences(context).edit()
                .remove(CLEANUP_PENDING)
                .remove(RECOVER_PHONE_TASKS)
                .apply();
    }

    private static SharedPreferences preferences(final Context context) {
        return context.getApplicationContext().getSharedPreferences(
                PREFERENCES, Context.MODE_PRIVATE);
    }
}
