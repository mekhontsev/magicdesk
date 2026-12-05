package io.github.mekhontsev.magicdesk;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.UUID;

/** Collect the Settings pairing code without closing Android's pairing prompt. */
public final class WirelessAdbPairingActivity extends Activity {
    private static final String CHANNEL = "wireless-adb-pairing";
    private static final String RESULT_CODE = "wireless_adb_pairing_code";
    private static final int NOTIFICATION = 27001;
    private static final int REQUEST_PERMISSIONS = 1;
    private static final long REPLY_WINDOW_MILLIS = 120_000;
    private static Uri sReply;
    private static long sReplyDeadline;
    private static boolean sPairing;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        final var required = new ArrayList<String>();
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            required.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!RuntimeCapabilities.canAccessLocalNetwork(this)) {
            required.add(Manifest.permission.ACCESS_LOCAL_NETWORK);
        }
        if (required.isEmpty()) showInstructions();
        else if (state == null) requestPermissions(required.toArray(String[]::new), REQUEST_PERMISSIONS);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQUEST_PERMISSIONS) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                && RuntimeCapabilities.canAccessLocalNetwork(this)) {
            showInstructions();
        } else {
            Toast.makeText(this, R.string.setup_adb_pair_permissions, Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void showInstructions() {
        UiDialogs.builder(this).setTitle(R.string.setup_adb_pair)
                .setMessage(R.string.setup_adb_pair_instructions)
                .setPositiveButton(R.string.setup_adb_developer_options, (dialog, which) -> openSettings())
                .setNegativeButton(R.string.action_close, null).setOnDismissListener(dialog -> finish()).show();
    }

    private void openSettings() {
        final NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL,
                getString(R.string.setup_adb_pair), NotificationManager.IMPORTANCE_DEFAULT));
        if (!notifications.areNotificationsEnabled()
                || notifications.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE) {
            Toast.makeText(this, R.string.setup_adb_pair_permissions, Toast.LENGTH_LONG).show();
            return;
        }
        if (sPairing) return;
        sReply = Uri.fromParts("magicdesk-adb-pairing", UUID.randomUUID().toString(), null);
        sReplyDeadline = SystemClock.elapsedRealtime() + REPLY_WINDOW_MILLIS;
        final var reply = PendingIntent.getBroadcast(this, 0,
                new Intent(this, ReplyReceiver.class).setData(sReply),
                PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_ONE_SHOT);
        final var input = new RemoteInput.Builder(RESULT_CODE).setLabel(getString(R.string.setup_adb_pair_code)).build();
        final var action = new Notification.Action.Builder(null, getString(R.string.setup_adb_pair_code), reply)
                .addRemoteInput(input).setAllowGeneratedReplies(false).build();
        notifications.notify(NOTIFICATION, notification(this, R.string.setup_adb_pair_notification)
                .addAction(action).setTimeoutAfter(REPLY_WINDOW_MILLIS).build());
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(":settings:fragment_args_key", "toggle_adb_wireless"));
        } catch (ActivityNotFoundException error) {
            sReply = null;
            notifications.cancel(NOTIFICATION);
            Toast.makeText(this, R.string.setup_adb_pair_failed, Toast.LENGTH_LONG).show();
        }
    }

    private static Notification.Builder notification(Context context, int message) {
        return new Notification.Builder(context, CHANNEL).setContentTitle(context.getString(R.string.app_name))
                .setContentText(context.getString(message)).setSmallIcon(R.drawable.ic_settings)
                .setGroup(CHANNEL).setVisibility(Notification.VISIBILITY_SECRET).setOnlyAlertOnce(true);
    }

    public static final class ReplyReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            if (sReply == null || !sReply.equals(intent.getData())
                    || SystemClock.elapsedRealtime() >= sReplyDeadline
                    || !RuntimeLimits.active().privilegedAllowed() || ShellBackend.active() != ShellBackend.ADB) {
                // A stale reply (expired, or from before a process restart) must still clear the input spinner.
                postResult(context, R.string.setup_adb_pair_failed);
                return;
            }
            sReply = null;
            final Bundle results = RemoteInput.getResultsFromIntent(intent);
            final CharSequence input = results == null ? null : results.getCharSequence(RESULT_CODE);
            final String code = input == null ? null : input.toString().trim();
            if (!WirelessAdbBootstrap.validCode(code)) {
                postResult(context, R.string.setup_adb_pair_failed);
                return;
            }
            sPairing = true;
            final var pending = goAsync();
            context.getSystemService(NotificationManager.class).notify(NOTIFICATION,
                    notification(context, R.string.setup_adb_pair_working).build());
            new Thread(() -> {
                int message = R.string.setup_adb_pair_failed;
                try {
                    WirelessAdbBootstrap.pair(context, code);
                    message = R.string.setup_adb_pair_done;
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                } catch (Exception | LinkageError error) {
                    android.util.Log.w("MagicDeskWirelessAdb", "Pairing failed", error);
                } finally {
                    final int result = message;
                    context.getMainExecutor().execute(() -> {
                        sPairing = false;
                        try { postResult(context, result); }
                        finally { pending.finish(); }
                    });
                }
            }, "MagicDeskAdbPairing").start();
        }
    }

    private static void postResult(Context context, int message) {
        final var open = PendingIntent.getActivity(context, 0, new Intent(context, ControlActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE);
        context.getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(context, message)
                .setStyle(new Notification.BigTextStyle().bigText(context.getString(message)))
                .setAutoCancel(true).setContentIntent(open).build());
    }
}
