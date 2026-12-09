package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Notifications grouped by application and user, newest application first; Linux applications are their own. */
final class NotificationGroups {
    record Group(String id, String packageName, int userId, String appName,
            List<DesktopNotificationListenerService.Entry> entries) {
        DesktopNotificationListenerService.Entry latest() {
            return entries.get(0);
        }

        List<String> clearableKeys() {
            final List<String> keys = new ArrayList<>();
            for (var entry : entries) if (entry.clearable) keys.add(entry.key);
            return keys;
        }
    }

    static List<Group> of(List<DesktopNotificationListenerService.Entry> entries) {
        // A group summary only repeats the children of its Android group, which can be shown in
        // other groups here: the system's summary of MagicDesk's notifications names no Linux
        // application. Hide a summary only while a child of the same Android group is present.
        final Set<String> children = new HashSet<>();
        for (var entry : entries) if (!entry.groupSummary && !entry.group.isEmpty()) children.add(androidGroup(entry));
        final Map<String, List<DesktopNotificationListenerService.Entry>> grouped = new LinkedHashMap<>();
        for (var entry : entries) {
            if (entry.groupSummary && !entry.group.isEmpty() && children.contains(androidGroup(entry))) continue;
            grouped.computeIfAbsent(id(entry), ignored -> new ArrayList<>()).add(entry);
        }
        final Comparator<DesktopNotificationListenerService.Entry> newest =
                Comparator.comparingLong((DesktopNotificationListenerService.Entry e) -> e.postTime).reversed();
        final List<Group> groups = new ArrayList<>();
        for (var values : grouped.values()) {
            final List<DesktopNotificationListenerService.Entry> shown = new ArrayList<>(values);
            shown.sort(newest);
            final var first = shown.get(0);
            groups.add(new Group(id(first), first.packageName, first.userId, first.appName, List.copyOf(shown)));
        }
        groups.sort(Comparator.comparing(Group::latest, newest));
        return groups;
    }

    private static String androidGroup(DesktopNotificationListenerService.Entry entry) {
        return entry.userId + "/" + entry.packageName + "/" + entry.group;
    }

    static String id(DesktopNotificationListenerService.Entry entry) {
        final String id = entry.userId + "/" + entry.packageName;
        return entry.source.isEmpty() ? id : id + "/" + entry.source;
    }

    private NotificationGroups() { }
}
