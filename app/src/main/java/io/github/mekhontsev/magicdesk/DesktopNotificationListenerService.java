package io.github.mekhontsev.magicdesk;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

public final class DesktopNotificationListenerService extends NotificationListenerService {
    private static final String TAG = "MagicDeskNotifications";
    private static final int MAX_NOTIFICATIONS = 100;
    private static final long REBIND_RECOVERY_DELAY_MS = 2_000L;
    private static final long REBIND_RETRY_DELAY_MS = 1_000L;
    private static final long REBIND_VERIFY_DELAY_MS = 2_000L;
    private static final long REBIND_RECOVERY_COOLDOWN_MS = 30_000L;
    private static final Object LOCK = new Object();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();
    private static final Set<String> UNREAD_KEYS = new LinkedHashSet<>();
    private static final Set<Listener> LISTENERS = new CopyOnWriteArraySet<>();
    private static boolean sSnapshotScheduled;
    private boolean mInventoryLoaded;
    private boolean mInventoryTruncated;

    private static WeakReference<DesktopNotificationListenerService> sInstance =
            new WeakReference<>(null);
    private static boolean sConnected;
    private static boolean sRebindRecoveryScheduled;
    private static long sRebindRecoveryGeneration;
    private static long sLastRebindRecoveryTime;
    private static String sConnectionIssueCode = "";

    interface Listener {
        void onNotificationsChanged(Snapshot snapshot);

        void onNotificationPopup(Entry entry);
    }

    static final class ActionEntry {
        final int index;
        final String title;

        ActionEntry(final int index, final String title) {
            this.index = index;
            this.title = title;
        }
    }

    static final class Entry {
        final String key;
        final String packageName;
        final int userId;
        final String appName;
        /** The application within the package that posted it: a Linux application, else empty. */
        final String source;
        final String title;
        final String text;
        final long postTime;
        final int importance;
        final int notificationFlags;
        final boolean hasContentIntent;
        final boolean clearable;
        final boolean ongoing;
        /** Android's group key, or empty for an ungrouped notification. */
        final String group;
        final boolean groupSummary;
        final boolean progress;
        final boolean matchesInterruptionFilter;
        final Icon icon;
        final List<ActionEntry> actions;

        Entry(final String key, final String packageName, final int userId, final String appName,
                final String source, final String title, final String text, final long postTime,
                final int importance, final int notificationFlags,
                final boolean hasContentIntent, final boolean clearable, final boolean ongoing,
                final String group, final boolean groupSummary, final boolean progress,
                final boolean matchesInterruptionFilter, final Icon icon,
                final List<ActionEntry> actions) {
            this.key = key;
            this.packageName = packageName;
            this.userId = userId;
            this.appName = appName;
            this.source = source;
            this.title = title;
            this.text = text;
            this.postTime = postTime;
            this.importance = importance;
            this.notificationFlags = notificationFlags;
            this.hasContentIntent = hasContentIntent;
            this.clearable = clearable;
            this.ongoing = ongoing;
            this.group = group;
            this.groupSummary = groupSummary;
            this.progress = progress;
            this.matchesInterruptionFilter = matchesInterruptionFilter;
            this.icon = icon;
            this.actions = actions;
        }

        boolean sameVisibleContent(final Entry other) {
            return other != null
                    && TextUtils.equals(title, other.title)
                    && TextUtils.equals(text, other.text)
                    && importance == other.importance
                    && notificationFlags == other.notificationFlags
                    && hasContentIntent == other.hasContentIntent
                    && clearable == other.clearable
                    && ongoing == other.ongoing
                    && TextUtils.equals(group, other.group)
                    && groupSummary == other.groupSummary
                    && progress == other.progress
                    && sameActions(actions, other.actions);
        }

        Entry ranked(final Ranking ranking) {
            int nextImportance = ranking.getImportance();
            boolean nextMatches = ranking.matchesInterruptionFilter();
            if (importance == nextImportance && matchesInterruptionFilter == nextMatches) return this;
            return new Entry(key, packageName, userId, appName, source, title, text, postTime, nextImportance,
                    notificationFlags, hasContentIntent, clearable, ongoing, group, groupSummary, progress,
                    nextMatches, icon, actions);
        }

        private static boolean sameActions(final List<ActionEntry> left,
                final List<ActionEntry> right) {
            if (left.size() != right.size()) {
                return false;
            }
            for (int index = 0; index < left.size(); index++) {
                final ActionEntry leftAction = left.get(index);
                final ActionEntry rightAction = right.get(index);
                if (leftAction.index != rightAction.index
                        || !TextUtils.equals(leftAction.title, rightAction.title)) {
                    return false;
                }
            }
            return true;
        }
    }

    static final class Snapshot {
        final List<Entry> entries;
        final int unreadCount;
        final boolean connected;
        final String connectionIssueCode;

        Snapshot(final List<Entry> entries, final int unreadCount,
                final boolean connected, final String connectionIssueCode) {
            this.entries = entries;
            this.unreadCount = unreadCount;
            this.connected = connected;
            this.connectionIssueCode = connectionIssueCode;
        }
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        synchronized (LOCK) {
            sInstance = new WeakReference<>(this);
            sConnected = true;
            sRebindRecoveryScheduled = false;
            sRebindRecoveryGeneration++;
            sConnectionIssueCode = "";
            mInventoryLoaded = false;
        }
        dispatchSnapshot();
        refreshActiveNotifications(getCurrentRanking());
        Log.i(TAG, "notification listener connected");
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        clearConnection();
        Log.w(TAG, "notification listener disconnected");
    }

    @Override
    public void onDestroy() {
        clearConnection();
        super.onDestroy();
    }

    @Override
    public void onNotificationPosted(final StatusBarNotification notification,
            final RankingMap rankingMap) {
        final Entry entry = DesktopNotificationMapper.fromSystemNotification(
                this, notification, rankingMap);
        if (entry == null) {
            return;
        }

        final Entry previous;
        final boolean popup;
        synchronized (LOCK) {
            if (sInstance.get() != this) return;
            previous = ENTRIES.put(entry.key, entry);
            final boolean visibleContentChanged = !entry.sameVisibleContent(previous);
            if (visibleContentChanged && !entry.ongoing
                    && !entry.groupSummary && !entry.progress) {
                UNREAD_KEYS.add(entry.key);
            }
            trimEntriesLocked();
            popup = ENTRIES.get(entry.key) == entry && shouldPopup(entry, previous, visibleContentChanged);
        }
        dispatchSnapshot();
        if (popup) {
            dispatchPopup(entry);
        }
    }

    @Override
    public void onNotificationRemoved(final StatusBarNotification notification,
            final RankingMap rankingMap, final int reason) {
        if (notification == null) {
            return;
        }
        synchronized (LOCK) {
            if (sInstance.get() != this || ENTRIES.remove(notification.getKey()) == null) return;
            UNREAD_KEYS.remove(notification.getKey());
        }
        dispatchSnapshot();
    }

    @Override
    public void onNotificationRankingUpdate(final RankingMap rankingMap) {
        boolean changed = false;
        synchronized (LOCK) {
            if (sInstance.get() != this) return;
            if (mInventoryLoaded && (!mInventoryTruncated || ENTRIES.size() == MAX_NOTIFICATIONS)) {
                if (rankingMap == null) return;
                final Ranking ranking = new Ranking();
                for (var row : ENTRIES.entrySet()) {
                    if (!rankingMap.getRanking(row.getKey(), ranking)) continue;
                    final Entry entry = row.getValue(), next = entry.ranked(ranking);
                    if (next != entry) {
                        row.setValue(next);
                        changed = true;
                    }
                }
                if (!changed) return;
            }
        }
        if (changed) dispatchSnapshot();
        else refreshActiveNotifications(rankingMap);
    }

    static ComponentName getComponentName(final Context context) {
        return new ComponentName(context, DesktopNotificationListenerService.class);
    }

    static boolean isAccessGranted(final Context context) {
        final NotificationManager manager =
                context.getSystemService(NotificationManager.class);
        return manager != null
                && manager.isNotificationListenerAccessGranted(getComponentName(context));
    }

    static void requestRebindIfGranted(final Context context) {
        if (!isAccessGranted(context)) {
            return;
        }
        final boolean connected;
        final boolean scheduleRecovery;
        final long recoveryGeneration;
        synchronized (LOCK) {
            connected = sConnected;
            final long now = SystemClock.elapsedRealtime();
            scheduleRecovery = !connected
                    && !sRebindRecoveryScheduled
                    && (sLastRebindRecoveryTime == 0L
                            || now - sLastRebindRecoveryTime
                                    >= REBIND_RECOVERY_COOLDOWN_MS);
            if (scheduleRecovery) {
                sRebindRecoveryScheduled = true;
                sRebindRecoveryGeneration++;
                sLastRebindRecoveryTime = now;
                sConnectionIssueCode = "";
            }
            recoveryGeneration = sRebindRecoveryGeneration;
        }
        if (!connected) {
            try {
                requestRebind(getComponentName(context));
            } catch (RuntimeException e) {
                Log.w(TAG, "public notification-listener rebind failed", e);
            }
            if (scheduleRecovery) {
                final Context applicationContext = context.getApplicationContext();
                MAIN_HANDLER.postDelayed(
                        () -> recoverNotificationListenerBinding(
                                applicationContext, recoveryGeneration),
                        REBIND_RECOVERY_DELAY_MS);
            }
        }
    }

    static void addListener(final Listener listener) {
        if (listener == null) {
            return;
        }
        if (LISTENERS.add(listener)) dispatchSnapshot();
    }

    static void removeListener(final Listener listener) {
        LISTENERS.remove(listener);
    }

    static Snapshot getSnapshot() {
        synchronized (LOCK) {
            return createSnapshotLocked();
        }
    }

    static void markAllRead() {
        final DesktopNotificationListenerService service;
        final String[] keys;
        synchronized (LOCK) {
            UNREAD_KEYS.clear();
            service = sInstance.get();
            keys = ENTRIES.keySet().toArray(new String[0]);
        }
        if (service != null && keys.length > 0) {
            try {
                service.setNotificationsShown(keys);
            } catch (RuntimeException e) {
                Log.w(TAG, "failed to mark notifications shown", e);
            }
        }
        dispatchSnapshot();
    }

    static void markRead(final Entry entry) {
        final DesktopNotificationListenerService service;
        synchronized (LOCK) {
            if (entry == null || ENTRIES.get(entry.key) != entry || !UNREAD_KEYS.remove(entry.key)) return;
            service = sInstance.get();
        }
        if (service != null) {
            try {
                service.setNotificationsShown(new String[] {entry.key});
            } catch (RuntimeException e) {
                Log.w(TAG, "failed to mark notification shown", e);
            }
        }
        dispatchSnapshot();
    }

    record Delivery(Entry entry, AndroidDesktopAction action, boolean autoCancel) {
        void confirmed() {
            markRead(entry);
            if (autoCancel) dismissNotification(entry);
        }
    }

    static Delivery prepareDelivery(final Entry entry, final Integer actionIndex) {
        final Notification notification = findEntryNotification(entry);
        if (notification == null) return null;
        final PendingIntent token;
        final String id;
        if (actionIndex == null) {
            token = notification.contentIntent;
            id = "notification-open";
        } else {
            final Notification.Action action = DesktopNotificationMapper.actionAt(notification, actionIndex);
            token = action == null ? null : action.actionIntent;
            id = "notification-action-" + actionIndex;
        }
        return token == null ? null : new Delivery(entry,
                AndroidDesktopAction.pendingIntent(id, "notification", token, DesktopLaunchPresentation.automatic()),
                actionIndex == null && (notification.flags & Notification.FLAG_AUTO_CANCEL) != 0);
    }

    static boolean dismissNotification(final String key) {
        return dismissNotification(currentEntry(key));
    }


    static boolean dismissNotification(final Entry entry) {
        final DesktopNotificationListenerService service;
        synchronized (LOCK) {
            if (entry == null || !entry.clearable || ENTRIES.get(entry.key) != entry) return false;
            service = sInstance.get();
        }
        if (service == null) return false;
        try {
            service.cancelNotification(entry.key);
        } catch (RuntimeException e) {
            Log.w(TAG, "failed to dismiss notification", e);
            return false;
        }
        synchronized (LOCK) {
            if (sInstance.get() == service && ENTRIES.remove(entry.key, entry)) UNREAD_KEYS.remove(entry.key);
        }
        dispatchSnapshot();
        return true;
    }

    /**
     * Do Not Disturb through the connected listener: notification-listener access already
     * authorizes this public API, so no privileged service is needed. Returns false when the
     * listener is not connected.
     */
    static boolean requestDoNotDisturb(final int filter) {
        final DesktopNotificationListenerService service;
        synchronized (LOCK) {
            service = sInstance.get();
        }
        if (service == null) return false;
        try {
            service.requestInterruptionFilter(filter);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "failed to change Do Not Disturb", e);
            return false;
        }
    }

    /** Dismisses several clearable notifications, such as one application's group. */
    static boolean dismissNotifications(final List<String> keys) {
        final DesktopNotificationListenerService service;
        final List<Entry> clearable = new ArrayList<>();
        synchronized (LOCK) {
            service = sInstance.get();
            if (service == null) return false;
            for (final String key : keys) {
                final Entry entry = ENTRIES.get(key);
                if (entry != null && entry.clearable) clearable.add(entry);
            }
        }
        if (clearable.isEmpty()) return false;
        try {
            service.cancelNotifications(clearable.stream().map(entry -> entry.key).toArray(String[]::new));
        } catch (RuntimeException e) {
            Log.w(TAG, "failed to dismiss notifications", e);
            return false;
        }
        synchronized (LOCK) {
            if (sInstance.get() == service) {
                for (final Entry entry : clearable) {
                    if (ENTRIES.remove(entry.key, entry)) UNREAD_KEYS.remove(entry.key);
                }
            }
        }
        dispatchSnapshot();
        return true;
    }

    static boolean clearAllNotifications() {
        final DesktopNotificationListenerService service;
        final List<Entry> clearable;
        synchronized (LOCK) {
            service = sInstance.get();
            if (service == null) return false;
            clearable = ENTRIES.values().stream().filter(entry -> entry.clearable).toList();
        }
        try {
            if (clearable.isEmpty()) return true;
            service.cancelNotifications(clearable.stream().map(entry -> entry.key).toArray(String[]::new));
        } catch (RuntimeException e) {
            Log.w(TAG, "failed to clear notifications", e);
            return false;
        }
        synchronized (LOCK) {
            if (sInstance.get() != service) return true;
            for (Entry entry : clearable) {
                if (ENTRIES.remove(entry.key, entry)) UNREAD_KEYS.remove(entry.key);
            }
        }
        dispatchSnapshot();
        return true;
    }

    private void refreshActiveNotifications(final RankingMap rankingMap) {
        final StatusBarNotification[] active;
        try {
            active = getActiveNotifications();
        } catch (RuntimeException e) {
            Log.w(TAG, "failed to load active notifications", e);
            CompatibilityDiagnostics.record(
                    "NOTIFICATIONS-006",
                    "Active Android notifications could not be loaded",
                    "",
                    e);
            return;
        }

        final Map<String, Entry> refreshed = new LinkedHashMap<>();
        if (active != null) {
            for (final StatusBarNotification notification : active) {
                final Entry entry =
                        DesktopNotificationMapper.fromSystemNotification(
                                this, notification, rankingMap);
                if (entry != null) {
                    refreshed.put(entry.key, entry);
                }
            }
        }

        synchronized (LOCK) {
            if (sInstance.get() != this) return;
            ENTRIES.clear();
            ENTRIES.putAll(refreshed);
            UNREAD_KEYS.retainAll(ENTRIES.keySet());
            mInventoryLoaded = active != null;
            mInventoryTruncated = false;
            trimEntriesLocked();
        }
        dispatchSnapshot();
    }

    private static boolean shouldPopup(final Entry entry, final Entry previous,
            final boolean visibleContentChanged) {
        return visibleContentChanged
                && entry.importance >= NotificationManager.IMPORTANCE_HIGH
                && entry.matchesInterruptionFilter
                && !entry.ongoing
                && !entry.groupSummary
                && !entry.progress
                && (previous == null
                        || (entry.notificationFlags
                                & Notification.FLAG_ONLY_ALERT_ONCE) == 0);
    }


    static Entry currentEntry(final String key) {
        synchronized (LOCK) {
            return ENTRIES.get(key);
        }
    }

    static boolean isCurrent(final Entry entry) {
        return entry != null && currentEntry(entry.key) == entry;
    }

    private static Notification findEntryNotification(final Entry entry) {
        final DesktopNotificationListenerService service;
        synchronized (LOCK) {
            if (entry == null || ENTRIES.get(entry.key) != entry) return null;
            service = sInstance.get();
        }
        if (service == null) return null;
        try {
            final StatusBarNotification[] notifications =
                    service.getActiveNotifications(new String[] {entry.key});
            if (notifications == null || notifications.length != 1) return null;
            final StatusBarNotification current = notifications[0];
            return current != null && entry.key.equals(current.getKey()) && entry.postTime == current.getPostTime()
                    ? current.getNotification() : null;
        } catch (RuntimeException e) {
            Log.w(TAG, "failed to resolve notification", e);
            return null;
        }
    }

    private void clearConnection() {
        synchronized (LOCK) {
            if (sInstance.get() != this) {
                return;
            }
            sInstance.clear();
            sConnected = false;
            ENTRIES.clear();
            UNREAD_KEYS.clear();
        }
        dispatchSnapshot();
    }

    private void trimEntriesLocked() {
        if (ENTRIES.size() <= MAX_NOTIFICATIONS) {
            return;
        }
        mInventoryTruncated = true;
        final List<Entry> sorted = sortedEntriesLocked();
        ENTRIES.clear();
        for (int index = 0; index < Math.min(MAX_NOTIFICATIONS, sorted.size()); index++) {
            final Entry entry = sorted.get(index);
            ENTRIES.put(entry.key, entry);
        }
        UNREAD_KEYS.retainAll(ENTRIES.keySet());
    }

    private static Snapshot createSnapshotLocked() {
        return new Snapshot(
                Collections.unmodifiableList(sortedEntriesLocked()),
                UNREAD_KEYS.size(),
                sConnected,
                sConnectionIssueCode);
    }

    private static void recoverNotificationListenerBinding(
            final Context context,
            final long generation) {
        synchronized (LOCK) {
            if (generation != sRebindRecoveryGeneration) {
                return;
            }
            if (sConnected || !sRebindRecoveryScheduled) {
                sRebindRecoveryScheduled = false;
                return;
            }
        }
        if (!isAccessGranted(context)) {
            synchronized (LOCK) {
                if (generation == sRebindRecoveryGeneration) {
                    sRebindRecoveryScheduled = false;
                }
            }
            return;
        }

        try {
            requestUnbind(getComponentName(context));
            Log.i(TAG, "notification listener recovery unbind requested");
        } catch (RuntimeException e) {
            Log.w(TAG, "public notification-listener unbind failed", e);
            finishNotificationListenerRecovery(
                    generation,
                    "Public notification-listener unbind failed: "
                            + describeFailure(e));
            return;
        }

        MAIN_HANDLER.postDelayed(
                () -> requestNotificationListenerRebind(
                        context, generation),
                REBIND_RETRY_DELAY_MS);
    }

    private static void requestNotificationListenerRebind(
            final Context context,
            final long generation) {
        synchronized (LOCK) {
            if (generation != sRebindRecoveryGeneration) {
                return;
            }
        }
        if (!isAccessGranted(context)) {
            synchronized (LOCK) {
                if (generation == sRebindRecoveryGeneration) {
                    sRebindRecoveryScheduled = false;
                }
            }
            return;
        }

        String failure = "";
        try {
            requestRebind(getComponentName(context));
            Log.i(TAG, "notification listener recovery rebind requested");
        } catch (RuntimeException e) {
            failure = "Public notification-listener rebind failed: "
                    + describeFailure(e);
            Log.w(TAG, "public notification-listener recovery rebind failed", e);
        }
        synchronized (LOCK) {
            if (generation != sRebindRecoveryGeneration) {
                return;
            }
            if (sConnected) {
                sRebindRecoveryScheduled = false;
                return;
            }
        }
        final String finalFailure = failure;
        MAIN_HANDLER.postDelayed(
                () -> finishNotificationListenerRecovery(
                        generation, finalFailure),
                REBIND_VERIFY_DELAY_MS);
    }

    private static void finishNotificationListenerRecovery(
            final long generation,
            final String failureDetail) {
        synchronized (LOCK) {
            if (generation != sRebindRecoveryGeneration) {
                return;
            }
            sRebindRecoveryScheduled = false;
            if (sConnected) {
                return;
            }
            sConnectionIssueCode = "NOTIFICATIONS-005";
        }
        final String detail = TextUtils.isEmpty(failureDetail)
                ? "The listener remained disconnected after the public unbind/rebind recovery"
                : failureDetail;
        CompatibilityDiagnostics.record(
                "NOTIFICATIONS-005",
                "The Android notification listener could not reconnect",
                detail);
        dispatchSnapshot();
    }

    private static String describeFailure(final RuntimeException exception) {
        return TextUtils.isEmpty(exception.getMessage())
                ? exception.getClass().getSimpleName()
                : exception.getMessage();
    }

    private static List<Entry> sortedEntriesLocked() {
        final List<Entry> entries = new ArrayList<>(ENTRIES.values());
        entries.sort(new Comparator<Entry>() {
            @Override
            public int compare(final Entry left, final Entry right) {
                return Long.compare(right.postTime, left.postTime);
            }
        });
        return entries;
    }

    private static void dispatchSnapshot() {
        synchronized (LOCK) {
            if (sSnapshotScheduled || LISTENERS.isEmpty()) return;
            sSnapshotScheduled = MAIN_HANDLER.post(DesktopNotificationListenerService::deliverSnapshot);
        }
    }

    private static void deliverSnapshot() {
        final Snapshot snapshot;
        synchronized (LOCK) {
            sSnapshotScheduled = false;
            if (LISTENERS.isEmpty()) return;
            snapshot = createSnapshotLocked();
        }
        for (Listener listener : LISTENERS) {
            try {
                listener.onNotificationsChanged(snapshot);
            } catch (RuntimeException error) {
                Log.w(TAG, "notification listener callback failed", error);
            }
        }
    }

    private static void dispatchPopup(final Entry entry) {
        // onNotificationPosted is a main-thread event; do not enqueue an alert past its removal.
        for (final Listener listener : LISTENERS) {
            try {
                listener.onNotificationPopup(entry);
            } catch (RuntimeException error) {
                Log.w(TAG, "notification popup callback failed", error);
            }
        }
    }
}
