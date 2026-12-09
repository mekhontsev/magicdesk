package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.junit.Test;

public final class NotificationGroupsTest {
    private static DesktopNotificationListenerService.Entry entry(String key, String pkg, int user, long time,
            boolean clearable, boolean summary) {
        return entry(key, pkg, "", user, time, clearable, summary);
    }

    private static DesktopNotificationListenerService.Entry entry(String key, String pkg, String source, int user,
            long time, boolean clearable, boolean summary) {
        return entry(key, pkg, source, user, time, clearable, "g", summary);
    }

    private static DesktopNotificationListenerService.Entry entry(String key, String pkg, String source, int user,
            long time, boolean clearable, String group, boolean summary) {
        return new DesktopNotificationListenerService.Entry(key, pkg, user,
                source.isEmpty() ? pkg + " app" : source, source, "t", "x", time, 3, 0,
                true, clearable, !clearable, group, summary, false, true, null, List.of());
    }

    @Test
    public void groupsByApplicationAndUserNewestFirst() {
        var groups = NotificationGroups.of(List.of(
                entry("a1", "chat", 0, 10, true, false),
                entry("b1", "mail", 0, 30, true, false),
                entry("a2", "chat", 0, 20, false, false),
                entry("w1", "chat", 10, 5, true, false)));
        assertEquals(List.of("0/mail", "0/chat", "10/chat"), groups.stream().map(NotificationGroups.Group::id).toList());
        var chat = groups.get(1);
        assertEquals(List.of("a2", "a1"), chat.entries().stream().map(e -> e.key).toList());
        assertEquals(List.of("a1"), chat.clearableKeys());
    }

    @Test
    public void linuxApplicationsAreGroupedApartFromMagicDeskAndEachOther() {
        var groups = NotificationGroups.of(List.of(
                entry("own", "magicdesk", 0, 40, true, false),
                entry("mail", "magicdesk", "Thunderbird", 0, 30, true, false),
                entry("chat", "magicdesk", "Element", 0, 20, true, false),
                entry("mail2", "magicdesk", "Thunderbird", 0, 10, true, false)));
        assertEquals(List.of("0/magicdesk", "0/magicdesk/Thunderbird", "0/magicdesk/Element"),
                groups.stream().map(NotificationGroups.Group::id).toList());
        assertEquals("Thunderbird", groups.get(1).appName());
        assertEquals(List.of("mail", "mail2"), groups.get(1).entries().stream().map(e -> e.key).toList());
    }

    @Test
    public void summariesHideBehindTheirChildrenButNotAlone() {
        var groups = NotificationGroups.of(List.of(
                entry("s", "chat", 0, 50, true, true),
                entry("c", "chat", 0, 40, true, false),
                entry("only", "mail", 0, 10, true, true)));
        assertEquals(List.of("c"), groups.get(0).entries().stream().map(e -> e.key).toList());
        assertEquals(List.of("only"), groups.get(1).entries().stream().map(e -> e.key).toList());
    }

    @Test
    public void aSummaryOfLinuxNotificationsDoesNotAppearAsMagicDesk() {
        // Android summarises an application's notifications without the Linux application extra.
        var groups = NotificationGroups.of(List.of(
                entry("auto", "magicdesk", 0, 50, false, true),
                entry("mail", "magicdesk", "Thunderbird", 0, 40, true, false),
                entry("chat", "magicdesk", "Element", 0, 30, true, false),
                entry("other", "mail", 10, 20, true, true)));
        assertEquals(List.of("0/magicdesk/Thunderbird", "0/magicdesk/Element", "10/mail"),
                groups.stream().map(NotificationGroups.Group::id).toList());
    }

    @Test
    public void aSummaryStaysWhenOnlyAnotherGroupOfItsApplicationIsPresent() {
        var groups = NotificationGroups.of(List.of(
                entry("inbox", "mail", "", 0, 50, true, "inbox", true),
                entry("sent", "mail", "", 0, 40, true, "sent", false),
                entry("loose", "mail", "", 0, 30, true, "", false),
                entry("work", "mail", "", 10, 20, true, "inbox", false)));
        assertEquals(List.of("inbox", "sent", "loose"),
                groups.get(0).entries().stream().map(e -> e.key).toList());
        var withChild = NotificationGroups.of(List.of(
                entry("inbox", "mail", "", 0, 50, true, "inbox", true),
                entry("message", "mail", "", 0, 40, true, "inbox", false)));
        assertEquals(List.of("message"), withChild.get(0).entries().stream().map(e -> e.key).toList());
    }
}
