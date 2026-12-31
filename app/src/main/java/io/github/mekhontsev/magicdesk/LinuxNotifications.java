package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import io.github.mekhontsev.magicdesk.LinuxNotificationBook.Entry;
import io.github.mekhontsev.magicdesk.LinuxNotificationBook.Key;
import io.github.mekhontsev.magicdesk.hosted.HostedNotification;

import java.util.function.Supplier;

/**
 * Android presentation of desktop notifications (org.freedesktop.Notifications) from the Linux
 * applications of one graphical session, served by the session's settings helpers. Invoked
 * actions and closures return to the helper that posted them. Main thread only.
 */
final class LinuxNotifications {
    static final String CHANNEL = "linux_notifications";
    static final String QUIET_CHANNEL = "linux_notifications_quiet";
    /** The posting Linux application, for the Desktop notification center. */
    static final String EXTRA_APP = "io.github.mekhontsev.magicdesk.LINUX_APP";
    /** Shown notifications per session and in total; Android refuses an application's excess. */
    static final int SESSION_LIMIT = 8, LIMIT = 24;
    /** Android drops an application's notification updates above five per second. */
    static final long SPACING_MILLIS = 300;
    static final String ACTION_OPEN = BuildConfig.APPLICATION_ID + ".linux.NOTIFICATION_OPEN";
    static final String ACTION_DISMISS = BuildConfig.APPLICATION_ID + ".linux.NOTIFICATION_DISMISS";
    private static final String TAG = "LinuxNotifications";
    // Sessions end with this process; a later process must not accept their notifications.
    private static final String PROCESS = java.util.UUID.randomUUID().toString();
    private static final String TAG_PREFIX = "linux/";
    private static final String EXTRA_PROCESS = "process", EXTRA_SESSION = "session", EXTRA_PEER = "peer",
            EXTRA_ID = "id", EXTRA_REVISION = "revision", EXTRA_KEY = "key";
    private static final int FLAGS = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LinuxNotificationBook<LinuxNotifications> BOOK =
            new LinuxNotificationBook<>(SESSION_LIMIT, LIMIT, new LinuxNotificationBook.Effects<>() {
                @Override public void forget(Key key, Entry<LinuxNotifications> entry) {
                    if (entry.expiry != null) MAIN.removeCallbacks(entry.expiry);
                    entry.expiry = null;
                    if (entry.revision == 0) return;
                    NotificationManager manager = entry.owner.context.getSystemService(NotificationManager.class);
                    if (manager != null) manager.cancel(tag(key), key.id());
                }
                @Override public void action(Entry<LinuxNotifications> entry, Key key, String action) {
                    entry.owner.replies.action(key.peer(), key.id(), action);
                }
                @Override public void closed(Entry<LinuxNotifications> entry, Key key, int reason) {
                    entry.owner.replies.closed(key.peer(), key.id(), reason);
                }
            });
    private static final Runnable FLUSH = LinuxNotifications::flush;
    private static long nextPost;
    private static boolean flushScheduled, staleCleared, channelsCreated;

    /** The session's route back to its settings helpers. */
    interface Replies {
        void action(int peer, int id, String key);
        void closed(int peer, int id, int reason);
    }

    private final Context context;
    private final String session, name;
    private final HostedWindowPresentation presentation;
    private final Supplier<RecentApplicationStore.Entry> recipe;
    private final Replies replies;
    private Icon icon;
    private Runnable iconRequest;
    private boolean iconRequested, closed;

    LinuxNotifications(Context context, String session, String name, HostedWindowPresentation presentation,
            Supplier<RecentApplicationStore.Entry> recipe, Replies replies) {
        this.context = context.getApplicationContext();
        this.session = session;
        this.name = name;
        this.presentation = presentation;
        this.recipe = recipe;
        this.replies = replies;
    }

    void post(int peer, HostedNotification notification) {
        if (closed) return;
        Key key = BOOK.post(this, session, peer, notification);
        Entry<LinuxNotifications> entry = BOOK.entry(key);
        if (entry.expiry != null) MAIN.removeCallbacks(entry.expiry);
        entry.expiry = null;
        // -1 leaves expiry to the server and 0 never expires: both stay until dismissed or withdrawn.
        if (notification.timeout() > 0) {
            Runnable expiry = () -> { if (BOOK.entry(key) == entry) BOOK.expire(key); };
            entry.expiry = expiry;
            RuntimeDelays.schedule(MAIN, expiry, RuntimeDelays.Reason.NOTIFICATION_EXPIRY, notification.timeout());
        }
        requestIcon();
        scheduleFlush();
    }

    /** The application closed its notification; its helper already reported the closure. */
    void withdraw(int peer, int id) { BOOK.forget(new Key(session, peer, id)); }

    /** The helper ended: nothing can receive this peer's actions any more. */
    void peerClosed(int peer) { for (Key key : BOOK.keys(session, peer)) BOOK.forget(key); }

    void close() {
        if (closed) return;
        closed = true;
        for (Key key : BOOK.keys(session, null)) BOOK.forget(key);
        if (iconRequest != null) iconRequest.run();
        iconRequest = null;
    }

    private void requestIcon() {
        if (iconRequested) return;
        iconRequested = true;
        RecentApplicationStore.Entry entry = recipe.get();
        if (entry == null) return;
        iconRequest = ApplicationIcons.get(context).request(ApplicationIcons.key(entry.shortcut(),
                entry.termuxPackage()), artwork -> {
            iconRequest = null;
            if (closed || artwork == null) return;
            icon = Icon.createWithBitmap(artwork);
            for (Key key : BOOK.keys(session, null)) BOOK.repost(key);
            scheduleFlush();
        });
    }

    private static void scheduleFlush() {
        if (flushScheduled || !BOOK.hasPending()) return;
        flushScheduled = true;
        RuntimeDelays.schedule(MAIN, FLUSH, RuntimeDelays.Reason.NOTIFICATION_PACING,
                Math.max(0, nextPost - SystemClock.uptimeMillis()));
    }

    private static void flush() {
        flushScheduled = false;
        Key key = BOOK.next();
        Entry<LinuxNotifications> entry = key == null ? null : BOOK.entry(key);
        if (entry != null) {
            entry.owner.show(key, entry);
            nextPost = SystemClock.uptimeMillis() + SPACING_MILLIS;
        }
        scheduleFlush();
    }

    private void show(Key key, Entry<LinuxNotifications> entry) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        clearStale(manager);
        HostedNotification notification = entry.notification;
        long revision = BOOK.nextRevision();
        String app = notification.app().isBlank() ? name : notification.app();
        // Low urgency and suppress-sound share the silent channel: the platform builder has no per-post silence.
        boolean quiet = notification.urgency() == HostedNotification.LOW || notification.has(HostedNotification.SILENT);
        var builder = new Notification.Builder(context, quiet ? QUIET_CHANNEL : CHANNEL)
                .setSmallIcon(R.drawable.ic_notifications)
                .setContentTitle(notification.summary().isEmpty() ? app : notification.summary())
                .setSubText(app)
                .setContentIntent(open(key, revision, null))
                .setDeleteIntent(PendingIntent.getBroadcast(context, 0,
                        intent(LinuxNotificationReceiver.class, ACTION_DISMISS, key, revision, null), FLAGS))
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setShowWhen(true);
        if (!notification.body().isEmpty()) builder.setContentText(notification.body())
                .setStyle(new Notification.BigTextStyle().bigText(notification.body()));
        if (icon != null) builder.setLargeIcon(icon);
        for (int index = 0; index < notification.keys().size(); index++)
            builder.addAction(new Notification.Action.Builder(null, notification.labels().get(index),
                    open(key, revision, notification.keys().get(index))).build());
        builder.getExtras().putString(EXTRA_APP, app);
        try {
            if (!channelsCreated) {
                ensureChannels(context, manager);
                channelsCreated = true;
            }
            manager.notify(tag(key), key.id(), builder.build());
            entry.published(revision);
        } catch (RuntimeException rejected) {
            Log.w(TAG, "Android rejected a notification from " + name, rejected);
        }
    }

    /** The notification and its buttons open an Activity: SystemUI grants it the foreground launch. */
    private PendingIntent open(Key key, long revision, String button) {
        return PendingIntent.getActivity(context, 0, intent(LinuxNotificationActivity.class, ACTION_OPEN, key,
                revision, button).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), FLAGS);
    }

    private Intent intent(Class<?> target, String action, Key key, long revision, String button) {
        return new Intent(context, target).setAction(action)
                .setIdentifier(tag(key) + "/" + key.id() + "/" + revision + (button == null ? "" : "/" + button))
                .putExtra(EXTRA_PROCESS, PROCESS).putExtra(EXTRA_SESSION, key.session())
                .putExtra(EXTRA_PEER, key.peer()).putExtra(EXTRA_ID, key.id())
                .putExtra(EXTRA_REVISION, revision).putExtra(EXTRA_KEY, button);
    }

    private static String tag(Key key) { return TAG_PREFIX + PROCESS + "/" + key.session() + "/" + key.peer(); }

    /** Notifications of ended processes cannot reach their applications. */
    private static void clearStale(NotificationManager manager) {
        if (staleCleared) return;
        staleCleared = true;
        try {
            for (StatusBarNotification active : manager.getActiveNotifications()) {
                String tag = active.getTag();
                if (tag != null && tag.startsWith(TAG_PREFIX) && !tag.startsWith(TAG_PREFIX + PROCESS + "/"))
                    manager.cancel(tag, active.getId());
            }
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Cannot inspect earlier Linux notifications", unavailable);
        }
    }

    private static void ensureChannels(Context context, NotificationManager manager) {
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                context.getString(R.string.linux_notifications), NotificationManager.IMPORTANCE_HIGH));
        manager.createNotificationChannel(new NotificationChannel(QUIET_CHANNEL,
                context.getString(R.string.linux_notifications_quiet), NotificationManager.IMPORTANCE_LOW));
    }

    private static Key key(Intent intent) {
        String session = intent.getStringExtra(EXTRA_SESSION);
        if (!PROCESS.equals(intent.getStringExtra(EXTRA_PROCESS)) || session == null) return null;
        return new Key(session, intent.getIntExtra(EXTRA_PEER, 0), intent.getIntExtra(EXTRA_ID, 0));
    }

    /**
     * The notification or one of its buttons was chosen. {@code done} runs once the session's
     * window has focus; false when the session or notification no longer exists.
     */
    static boolean open(Activity activity, Intent intent, Runnable done) {
        Key key = key(intent);
        Entry<LinuxNotifications> entry = key == null ? null : BOOK.choose(key, intent.getLongExtra(EXTRA_REVISION, -1), intent.getStringExtra(EXTRA_KEY));
        if (entry == null) {
            if (key == null || BOOK.entry(key) == null) cancel(activity, intent);
            return false;
        }
        entry.owner.focus(done);
        return true;
    }

    /** Cancels a notification of an ended session or process, as its intent names it. */
    private static void cancel(Context context, Intent intent) {
        String session = intent.getStringExtra(EXTRA_SESSION), process = intent.getStringExtra(EXTRA_PROCESS);
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (session == null || process == null || manager == null) return;
        manager.cancel(TAG_PREFIX + process + "/" + session + "/" + intent.getIntExtra(EXTRA_PEER, 0),
                intent.getIntExtra(EXTRA_ID, 0));
    }

    /** Dismissed in the Android shade or the Desktop notification center. */
    static void dismissed(Intent intent) {
        Key key = key(intent);
        if (key != null) BOOK.dismissed(key, intent.getLongExtra(EXTRA_REVISION, -1));
    }

    /** Desktop workspaces focus through their task gateway; other displays bring the own task forward. */
    private void focus(Runnable done) {
        Activity host = presentation.requestHost();
        if (host == null) { done.run(); return; }
        int display = host.getDisplay().getDisplayId(), task = host.getTaskId();
        var frame = BuiltInWindowRegistry.composedFrame(task);
        if (frame != null && display == frame.sourceId()) {
            frame.present(frame.target(), null, DesktopLaunchPresentation.automatic(), result -> {
                if (!result.succeeded()) Log.w(TAG, "Cannot focus " + name + ": " + result.error);
                done.run();
            });
            return;
        }
        if (DesktopRuntimeBridge.hasWorkspace(display)) {
            MagicDeskRuntime.focusDesktopTask(display, task, result -> MAIN.post(() -> {
                if (!result.success) Log.w(TAG, "Cannot focus " + name + ": " + result.message);
                done.run();
            }));
            return;
        }
        try {
            ActivityManager manager = context.getSystemService(ActivityManager.class);
            if (manager != null) for (var appTask : manager.getAppTasks())
                if (appTask.getTaskInfo().taskId == task) { appTask.moveToFront(); break; }
        } catch (RuntimeException error) {
            Log.w(TAG, "Cannot focus " + name, error);
        }
        done.run();
    }
}
