package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Reversible ownership of Android port associations, never ownership of key streams. */
final class InputRoutingLease {
    interface Api {
        FrameworkInputRoutingSnapshot snapshot() throws IOException;
        void setUniqueId(String port, String uniqueId) throws IOException;
        void setDisplayPort(String port, Integer displayPort) throws IOException;
    }

    interface Storage {
        Map<String, Entry> read() throws IOException;
        void write(Map<String, Entry> entries) throws IOException;
    }

    static final class Entry {
        final String target;
        final String previousUniqueId;
        final Integer previousDisplayPort;
        // Set only while a retarget is in flight: the route may still point here.
        final String retargetFrom;

        Entry(final String target, final String previousUniqueId,
                final Integer previousDisplayPort) {
            this(target, previousUniqueId, previousDisplayPort, null);
        }

        Entry(final String target, final String previousUniqueId,
                final Integer previousDisplayPort, final String retargetFrom) {
            this.target = target;
            this.previousUniqueId = previousUniqueId;
            this.previousDisplayPort = previousDisplayPort;
            this.retargetFrom = retargetFrom;
        }

        boolean ownsRoute(final String uniqueId) {
            return Objects.equals(uniqueId, target)
                    || retargetFrom != null && Objects.equals(uniqueId, retargetFrom);
        }
    }

    private final Api mApi;
    private final Storage mStorage;
    private final Map<String, Entry> mOwned = new LinkedHashMap<>();

    InputRoutingLease(final Api api, final Storage storage) {
        mApi = api;
        mStorage = storage;
    }

    void recover() throws IOException {
        if (!mOwned.isEmpty()) {
            throw new IllegalStateException("cannot recover an active routing lease");
        }
        mOwned.putAll(mStorage.read());
        release();
    }

    void reconcile(final String target, final Set<String> ports) throws IOException {
        if (target == null || target.isEmpty()) {
            throw new IllegalArgumentException("missing routing display identity");
        }
        final FrameworkInputRoutingSnapshot before = mApi.snapshot();
        for (final String port : new ArrayList<>(mOwned.keySet())) {
            if (!ports.contains(port)) {
                restore(port, before);
            }
        }
        for (final String port : ports) {
            final Entry owned = mOwned.get(port);
            if (owned != null) {
                if (!owned.target.equals(target)) {
                    throw new IOException("input lease cannot change displays");
                }
                final String uniqueId = before.uniqueIds.get(port);
                final Integer displayPort = before.runtimePorts.get(port);
                if ((!owned.ownsRoute(uniqueId)
                        && !Objects.equals(uniqueId, owned.previousUniqueId))
                        || (displayPort != null
                        && !Objects.equals(displayPort, owned.previousDisplayPort))) {
                    throw new IOException("input route changed by another owner: " + port);
                }
                // Retry an incomplete acquisition without replacing its original journal.
                if (!Objects.equals(uniqueId, target)) {
                    mApi.setUniqueId(port, target);
                }
                if (displayPort != null) {
                    mApi.setDisplayPort(port, null);
                }
                continue;
            }
            // A firmware-static port cannot be cleared by the runtime API.
            // Never pretend its device now follows our unique-id association.
            if (before.staticPorts.containsKey(port)) {
                throw new IOException("input port has a firmware-static display route: " + port);
            }
            final Entry entry = new Entry(target, before.uniqueIds.get(port),
                    before.runtimePorts.get(port));
            mOwned.put(port, entry);
            try {
                // Journal before either Binder call, including uncertain acknowledgement.
                mStorage.write(mOwned);
            } catch (IOException error) {
                mOwned.remove(port);
                throw error;
            }
            if (!Objects.equals(entry.previousUniqueId, target)) {
                mApi.setUniqueId(port, target);
            }
            if (entry.previousDisplayPort != null) {
                mApi.setDisplayPort(port, null);
            }
        }
    }

    /**
     * Moves every owned route to another display in place, keeping each port's original
     * pre-lease state. The journal records both targets until all routes have moved, so
     * recovery after an interrupted retarget still restores every port.
     */
    void retarget(final String target, final Set<String> ports) throws IOException {
        if (target == null || target.isEmpty()) {
            throw new IllegalArgumentException("missing routing display identity");
        }
        final FrameworkInputRoutingSnapshot before = mApi.snapshot();
        final Map<String, Entry> moving = new LinkedHashMap<>();
        for (final Map.Entry<String, Entry> item : mOwned.entrySet()) {
            final Entry owned = item.getValue();
            final String uniqueId = before.uniqueIds.get(item.getKey());
            if (owned.target.equals(target)) {
                moving.put(item.getKey(), owned);
                continue;
            }
            if (!owned.ownsRoute(uniqueId) && !Objects.equals(uniqueId, owned.previousUniqueId)) {
                throw new IOException("input route changed by another owner: " + item.getKey());
            }
            moving.put(item.getKey(), new Entry(target, owned.previousUniqueId,
                    owned.previousDisplayPort, owned.target));
        }
        final Map<String, Entry> previous = new LinkedHashMap<>(mOwned);
        mOwned.clear();
        mOwned.putAll(moving);
        try {
            mStorage.write(mOwned);
        } catch (IOException error) {
            mOwned.clear();
            mOwned.putAll(previous);
            throw error;
        }
        for (final Map.Entry<String, Entry> item : moving.entrySet()) {
            if (!Objects.equals(before.uniqueIds.get(item.getKey()), target)) {
                mApi.setUniqueId(item.getKey(), target);
            }
        }
        final Map<String, Entry> settled = new LinkedHashMap<>();
        for (final Map.Entry<String, Entry> item : moving.entrySet()) {
            final Entry entry = item.getValue();
            settled.put(item.getKey(), new Entry(target, entry.previousUniqueId, entry.previousDisplayPort));
        }
        mOwned.clear();
        mOwned.putAll(settled);
        mStorage.write(mOwned);
        reconcile(target, ports);
    }

    void release() throws IOException {
        if (mOwned.isEmpty()) {
            return;
        }
        final FrameworkInputRoutingSnapshot current = mApi.snapshot();
        IOException failure = null;
        for (final String port : new ArrayList<>(mOwned.keySet())) {
            try {
                restore(port, current);
            } catch (IOException error) {
                failure = ResourceCleanup.combine(failure, error);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    Set<String> ports() {
        return Set.copyOf(mOwned.keySet());
    }

    private void restore(final String port, final FrameworkInputRoutingSnapshot current)
            throws IOException {
        final Entry entry = mOwned.get(port);
        // Each map has independent ownership. Preserve a route changed by another
        // owner, and recover even when only the first acquisition write completed.
        if (entry.previousDisplayPort != null && !current.runtimePorts.containsKey(port)) {
            mApi.setDisplayPort(port, entry.previousDisplayPort);
        }
        if (!Objects.equals(entry.previousUniqueId, entry.target)
                && entry.ownsRoute(current.uniqueIds.get(port))) {
            mApi.setUniqueId(port, entry.previousUniqueId);
        }
        mOwned.remove(port);
        try {
            mStorage.write(mOwned);
        } catch (IOException error) {
            mOwned.put(port, entry);
            throw error;
        }
    }
}
