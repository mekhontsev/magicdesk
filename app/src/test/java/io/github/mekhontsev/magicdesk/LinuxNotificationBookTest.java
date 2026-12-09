package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import io.github.mekhontsev.magicdesk.LinuxNotificationBook.Entry;
import io.github.mekhontsev.magicdesk.LinuxNotificationBook.Key;
import io.github.mekhontsev.magicdesk.hosted.HostedNotification;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public final class LinuxNotificationBookTest {
    /** Effects in order, as text. */
    private final List<String> effects = new ArrayList<>();
    private final LinuxNotificationBook<String> book = new LinuxNotificationBook<>(2, 3, new LinuxNotificationBook.Effects<>() {
        @Override public void forget(Key key, Entry<String> entry) {
            effects.add("forget " + name(key) + (entry.revision == 0 ? "" : " shown"));
        }
        @Override public void action(Entry<String> entry, Key key, String action) {
            effects.add(entry.owner + " action " + name(key) + " " + action);
        }
        @Override public void closed(Entry<String> entry, Key key, int reason) {
            effects.add(entry.owner + " closed " + name(key) + " " + reason);
        }
    });

    private static String name(Key key) { return key.session() + "/" + key.peer() + "/" + key.id(); }

    private static HostedNotification notification(int id, int flags, String... actions) {
        return HostedNotification.of(id, HostedNotification.NORMAL, flags, -1, "App", "Summary " + id, "", actions);
    }

    private Key post(String session, int peer, int id) { return post(session, peer, notification(id, 0)); }

    private Key post(String session, int peer, HostedNotification notification) {
        return book.post("owner-" + session, session, peer, notification);
    }

    private List<String> drain() {
        List<String> posts = new ArrayList<>();
        for (Key key = book.next(); key != null; key = book.next()) {
            book.entry(key).published(book.nextRevision());
            posts.add(name(key));
        }
        return posts;
    }

    @Test public void replacementsCoalesceAndKeepTheirPlaceInTheQueue() {
        Key first = post("a", 1, 1);
        post("b", 1, 1);
        post("a", 1, notification(1, HostedNotification.SILENT));
        assertEquals(List.of("a/1/1", "b/1/1"), drain());
        assertTrue(book.entry(first).notification.has(HostedNotification.SILENT));
        assertFalse(book.hasPending());
        book.repost(first);
        book.repost(new Key("a", 1, 9));
        assertEquals(List.of("a/1/1"), drain());
        assertEquals(List.of(), effects);
    }

    @Test public void newNotificationsExpireTheSessionsOldestThenTheOldestOfAll() {
        post("a", 1, 1);
        post("a", 2, 1);
        post("a", 1, 1); // a replacement is the newest; it never makes room
        post("a", 1, 2);
        assertEquals(List.of("forget a/2/1", "owner-a closed a/2/1 1"), effects);
        effects.clear();
        post("b", 1, 1);
        post("c", 1, 1);
        assertEquals(List.of("forget a/1/1", "owner-a closed a/1/1 1"), effects);
        assertEquals(List.of(new Key("a", 1, 2)), book.keys("a", null));
        assertEquals(List.of("a/1/2", "b/1/1", "c/1/1"), drain());
    }

    @Test public void endedHelpersSessionsAndWithdrawalsTellNobody() {
        Key withdrawn = post("a", 1, 1);
        post("a", 2, 1);
        post("b", 1, 1);
        drain();
        book.forget(withdrawn);
        for (Key key : book.keys("a", 2)) book.forget(key);
        for (Key key : book.keys("b", null)) book.forget(key);
        assertEquals(List.of("forget a/1/1 shown", "forget a/2/1 shown", "forget b/1/1 shown"), effects);
        assertNull(book.entry(withdrawn));
        Key pending = post("a", 1, 2);
        book.forget(pending);
        assertNull(book.next());
    }

    @Test public void onlyTheLatestPostCanBeDismissed() {
        Key key = post("a", 1, 1);
        drain();
        long first = book.entry(key).revision;
        post("a", 1, 1);
        assertNull(book.choose(key, first, null));
        assertFalse(book.dismissed(key, first));
        drain();
        assertNull(book.choose(key, first, null));
        assertFalse(book.dismissed(key, first));
        assertFalse(book.dismissed(new Key("a", 1, 2), 0));
        assertEquals(List.of(), effects);
        assertTrue(book.dismissed(key, book.entry(key).revision));
        // Android already removed it: forgetting does not cancel it again.
        assertEquals(List.of("forget a/1/1", "owner-a closed a/1/1 2"), effects);
        assertNull(book.entry(key));
    }

    @Test public void choosingReportsTheActionBeforeTheClosureUnlessResident() {
        Key plain = post("a", 1, notification(1, 0, "reply", "Reply"));
        Key withDefault = post("a", 1, notification(2, HostedNotification.DEFAULT_ACTION));
        Key resident = post("b", 1, notification(3, HostedNotification.RESIDENT, "snooze", "Snooze"));
        drain();
        assertSame(book.entry(plain), book.choose(plain, 1, null));
        assertEquals(List.of("forget a/1/1 shown", "owner-a closed a/1/1 2"), effects);
        effects.clear();
        book.choose(withDefault, 2, null);
        assertEquals(List.of("owner-a action a/1/2 default", "forget a/1/2 shown", "owner-a closed a/1/2 2"), effects);
        effects.clear();
        Entry<String> kept = book.entry(resident);
        assertSame(kept, book.choose(resident, 3, "snooze"));
        assertSame(kept, book.choose(resident, 3, "missing"));
        assertSame(kept, book.choose(resident, 3, null));
        assertEquals(List.of("owner-b action b/1/3 snooze"), effects);
        assertNull(book.choose(plain, 1, "reply"));
    }

    @Test public void expiryClosesOnlyShownNotifications() {
        Key key = post("a", 1, 1);
        book.expire(key);
        book.expire(key);
        assertEquals(List.of("forget a/1/1", "owner-a closed a/1/1 1"), effects);
        assertNull(book.next());
    }
}
