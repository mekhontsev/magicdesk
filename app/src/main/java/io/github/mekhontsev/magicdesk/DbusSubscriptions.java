package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.json.JSONException;

/** Explicit match rules, bound to their guest connection and command runtime. */
final class DbusSubscriptions implements AutoCloseable {
    interface Peer {
        boolean alive();
        void changeMatch(boolean add, int bus, String rule, int timeout) throws IOException, JSONException;
    }

    private static final class Match {
        final Peer peer;
        final int bus;
        final String rule;
        private boolean removed;

        Match(Peer peer, int bus, String rule) {
            this.peer = peer; this.bus = bus; this.rule = rule;
        }

        synchronized void remove(int timeout) throws IOException, JSONException {
            if (removed) return;
            peer.changeMatch(false, bus, rule, timeout);
            removed = true;
        }

        void discard() {
            try { remove(1000); } catch (IOException | JSONException ignored) { }
        }
    }

    private final Map<String, Match> active = new HashMap<>();
    private int pending;
    private boolean closed;

    String subscribe(Peer peer, int bus, String rule, int timeout) throws IOException, JSONException {
        if (rule.length() > 4096) throw new IllegalArgumentException("D-Bus match rule too long");
        var match = new Match(peer, bus, rule);
        String id = UUID.randomUUID().toString();
        synchronized (this) {
            if (closed) throw new IOException("D-Bus subscriptions closed");
            active.values().removeIf(value -> !value.peer.alive());
            if (active.size() + pending >= 32) throw new IOException("D-Bus subscription limit");
            ++pending;
        }
        boolean installed = false, published = false;
        try {
            peer.changeMatch(true, bus, rule, timeout);
            installed = true;
            synchronized (this) {
                if (closed) throw new IOException("D-Bus subscriptions closed");
                active.put(id, match);
                --pending;
                published = true;
            }
            return id;
        } finally {
            if (!published) {
                synchronized (this) { --pending; }
                // If close won the race, the caller that received AddMatch's acknowledgement
                // is the only owner that can remove the rule.
                if (installed) match.discard();
            }
        }
    }

    void release(Peer peer, String id, int timeout) throws IOException, JSONException {
        final Match match;
        synchronized (this) {
            match = active.get(id);
            if (match == null || match.peer != peer) throw new IllegalArgumentException("Unknown D-Bus subscription");
        }
        match.remove(timeout);
        synchronized (this) { active.remove(id, match); }
    }

    @Override public void close() {
        final List<Match> detached;
        synchronized (this) {
            if (closed) return;
            closed = true;
            detached = List.copyOf(active.values());
            active.clear();
        }
        ResourceCleanup.all(detached, Match::discard, null);
    }
}
