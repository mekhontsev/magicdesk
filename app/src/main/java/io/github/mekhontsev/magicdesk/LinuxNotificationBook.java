package io.github.mekhontsev.magicdesk;

import io.github.mekhontsev.magicdesk.hosted.HostedNotification;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * The Linux notifications MagicDesk shows for every session, oldest first, and the order of
 * their Android posts. It decides what exists and what each helper is told; the Android adapter
 * presents. Main thread only.
 */
final class LinuxNotificationBook<O> {
    record Key(String session, int peer, int id) { }

    static final class Entry<O> {
        final O owner;
        HostedNotification notification;
        /** Of the latest Android post; 0 until the first and after Android removed it. */
        long revision;
        HostedNotification displayed;
        void published(long revision) { this.revision = revision; displayed = notification; }
        boolean accepts(long revision) {
            return revision > 0 && this.revision == revision && displayed == notification;
        }
        Runnable expiry;
        Entry(O owner) { this.owner = owner; }
    }

    interface Effects<O> {
        /** Stops presenting a removed notification. */
        void forget(Key key, Entry<O> entry);
        /** Reports an invoked action to the helper that posted the notification. */
        void action(Entry<O> entry, Key key, String action);
        /** Reports a closure MagicDesk or the user decided to the helper that posted it. */
        void closed(Entry<O> entry, Key key, int reason);
    }

    private final int sessionLimit, limit;
    private final Effects<O> effects;
    private final LinkedHashMap<Key, Entry<O>> shown = new LinkedHashMap<>();
    /** Waiting for their Android post, in request order; a replacement keeps its place. */
    private final LinkedHashSet<Key> pending = new LinkedHashSet<>();
    private long revisions;

    LinuxNotificationBook(int sessionLimit, int limit, Effects<O> effects) {
        this.sessionLimit = sessionLimit;
        this.limit = limit;
        this.effects = effects;
    }

    /**
     * Records a new or replacing notification as the newest and queues its Android post. A new
     * one first expires its session's oldest at the session limit, else the oldest of all.
     */
    Key post(O owner, String session, int peer, HostedNotification notification) {
        Key key = new Key(session, peer, notification.id());
        Entry<O> entry = shown.remove(key);
        if (entry == null) {
            List<Key> own = keys(session, null);
            if (own.size() >= sessionLimit) expire(own.get(0));
            else if (shown.size() >= limit) expire(shown.keySet().iterator().next());
            entry = new Entry<>(owner);
        }
        entry.notification = notification;
        shown.put(key, entry);
        pending.add(key);
        return key;
    }

    Entry<O> entry(Key key) { return shown.get(key); }

    /** Queues another Android post of a shown notification, for example with new artwork. */
    void repost(Key key) { if (shown.containsKey(key)) pending.add(key); }

    List<Key> keys(String session, Integer peer) {
        List<Key> keys = new ArrayList<>();
        for (Key key : shown.keySet())
            if (key.session().equals(session) && (peer == null || key.peer() == peer)) keys.add(key);
        return keys;
    }

    /** The application withdrew it, or its helper or session ended: nobody is told. */
    void forget(Key key) {
        Entry<O> entry = shown.remove(key);
        if (entry == null) return;
        pending.remove(key);
        effects.forget(key, entry);
    }

    /** MagicDesk closed it on behalf of its application. */
    void expire(Key key) {
        Entry<O> entry = shown.get(key);
        if (entry == null) return;
        forget(key);
        effects.closed(entry, key, HostedNotification.EXPIRED);
    }

    boolean hasPending() { return !pending.isEmpty(); }

    /** The next notification to post to Android, or null. */
    Key next() {
        Iterator<Key> iterator = pending.iterator();
        if (!iterator.hasNext()) return null;
        Key key = iterator.next();
        iterator.remove();
        return key;
    }

    long nextRevision() { return ++revisions; }

    /** Dismissed in Android: only the notification's latest post can close it. */
    boolean dismissed(Key key, long revision) {
        Entry<O> entry = shown.get(key);
        if (entry == null || !entry.accepts(revision)) return false;
        entry.revision = 0;
        forget(key);
        effects.closed(entry, key, HostedNotification.DISMISSED);
        return true;
    }

    /**
     * The notification ({@code button} null) or one of its buttons was chosen. Reports the
     * action, then the closure unless the notification is resident. Null when it no longer exists.
     */
    Entry<O> choose(Key key, long revision, String button) {
        Entry<O> entry = shown.get(key);
        if (entry == null || !entry.accepts(revision)) return null;
        HostedNotification notification = entry.notification;
        String action = button != null ? (notification.keys().contains(button) ? button : null)
                : notification.has(HostedNotification.DEFAULT_ACTION) ? HostedNotification.DEFAULT_KEY : null;
        if (action != null) effects.action(entry, key, action);
        if (!notification.has(HostedNotification.RESIDENT)) {
            forget(key);
            effects.closed(entry, key, HostedNotification.DISMISSED);
        }
        return entry;
    }
}
