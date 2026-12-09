package io.github.mekhontsev.magicdesk;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Bundle;
import android.service.notification.NotificationListenerService.Ranking;
import android.service.notification.NotificationListenerService.RankingMap;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class DesktopNotificationMapper {
    private DesktopNotificationMapper() {
    }

    static DesktopNotificationListenerService.Entry fromSystemNotification(
            final Context context,
            final StatusBarNotification statusBarNotification,
            final RankingMap rankingMap) {
        if (statusBarNotification == null) {
            return null;
        }
        final Notification notification =
                statusBarNotification.getNotification();
        if (notification == null || !includeNotification(context.getPackageName(),
                statusBarNotification.getPackageName(), notification.getChannelId())) {
            return null;
        }

        final Ranking ranking = new Ranking();
        final boolean hasRanking = rankingMap != null
                && rankingMap.getRanking(
                        statusBarNotification.getKey(), ranking);
        final int importance = hasRanking
                ? ranking.getImportance()
                : NotificationManager.IMPORTANCE_DEFAULT;
        final boolean matchesInterruptionFilter =
                !hasRanking || ranking.matchesInterruptionFilter();
        final Bundle extras = notification.extras == null
                ? Bundle.EMPTY : notification.extras;
        final int progressMax =
                extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
        final boolean progress = progressMax > 0
                || extras.getBoolean(
                        Notification.EXTRA_PROGRESS_INDETERMINATE, false);

        final List<DesktopNotificationListenerService.ActionEntry> actions =
                new ArrayList<>();
        if (notification.actions != null) {
            for (int index = 0;
                    index < notification.actions.length;
                    index++) {
                final Notification.Action action =
                        notification.actions[index];
                if (!canInvoke(action)) continue;
                actions.add(
                        new DesktopNotificationListenerService.ActionEntry(
                                index, preview(60, action.title)));
            }
        }

        final int userId = FrameworkUserApi.userId(statusBarNotification.getUser());
        final String source = linuxApplication(context.getPackageName(),
                statusBarNotification.getPackageName(), notification.getChannelId(),
                extras.getString(LinuxNotifications.EXTRA_APP));
        return new DesktopNotificationListenerService.Entry(
                statusBarNotification.getKey(),
                statusBarNotification.getPackageName(),
                userId,
                source.isEmpty() ? loadApplicationLabel(
                        context, userId, statusBarNotification.getPackageName()) : source,
                source,
                preview(160, extras.getCharSequence(Notification.EXTRA_TITLE)),
                getNotificationText(extras),
                statusBarNotification.getPostTime(),
                importance,
                notification.flags,
                notification.contentIntent != null,
                statusBarNotification.isClearable(),
                statusBarNotification.isOngoing(),
                (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0,
                progress,
                matchesInterruptionFilter,
                notification.getLargeIcon() != null
                        ? notification.getLargeIcon()
                        : notification.getSmallIcon(),
                Collections.unmodifiableList(actions));
    }

    static boolean includeNotification(String ownPackage, String sourcePackage, String channelId) {
        // Script, terminal and Linux application messages are user content, unlike the runtime's status.
        return !ownPackage.equals(sourcePackage) || UserInteractions.CHANNEL.equals(channelId)
                || TerminalNotifications.CHANNEL.equals(channelId) || linuxChannel(channelId);
    }

    /** The Linux application that posted one of MagicDesk's Linux notifications, else empty. */
    static String linuxApplication(String ownPackage, String sourcePackage, String channelId, String app) {
        if (!ownPackage.equals(sourcePackage) || !linuxChannel(channelId) || app == null) return "";
        return preview(60, app);
    }

    private static boolean linuxChannel(String channelId) {
        return LinuxNotifications.CHANNEL.equals(channelId) || LinuxNotifications.QUIET_CHANNEL.equals(channelId);
    }

    static boolean canInvoke(final Notification.Action action) {
        return action != null && action.actionIntent != null && action.getRemoteInputs() == null
                && !TextUtils.isEmpty(action.title);
    }

    static Notification.Action actionAt(final Notification notification, final int index) {
        if (notification == null || notification.actions == null || index < 0
                || index >= notification.actions.length) return null;
        final Notification.Action action = notification.actions[index];
        return canInvoke(action) ? action : null;
    }

    private static String loadApplicationLabel(
            final Context context, final int userId, final String packageName) {
        try {
            if (!AppProfile.current(context).owns(userId)) {
                return packageName;
            }
            return context.getPackageManager()
                    .getApplicationInfo(packageName, 0)
                    .loadLabel(context.getPackageManager())
                    .toString();
        } catch (Exception ignored) {
            return packageName;
        }
    }

    private static String getNotificationText(final Bundle extras) {
        final CharSequence bigText =
                extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (!TextUtils.isEmpty(bigText)) {
            return preview(600, bigText);
        }
        final CharSequence text =
                extras.getCharSequence(Notification.EXTRA_TEXT);
        if (!TextUtils.isEmpty(text)) {
            return preview(600, text);
        }
        return preview(600, extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES));
    }

    /** Equivalent to joining nonempty lines then trimming, without flattening unbounded extras. */
    static String preview(final int limit, final CharSequence... lines) {
        if (lines == null || limit <= 0) return "";
        final StringBuilder prefix = new StringBuilder();
        int end = 0;
        for (CharSequence line : lines) {
            if (line == null || line.length() == 0) continue;
            if (end > 0 && prefix.length() < limit) prefix.append('\n');
            for (int i = 0, length = line.length(); i < length; i++) {
                char ch = line.charAt(i);
                if (ch <= ' ' && end == 0) continue;
                if (prefix.length() == limit) {
                    if (ch > ' ') return BoundedText.prefix(prefix, limit - 1) + "\u2026";
                } else {
                    prefix.append(ch);
                    if (ch > ' ') end = prefix.length();
                }
            }
        }
        return prefix.substring(0, end);
    }
}
