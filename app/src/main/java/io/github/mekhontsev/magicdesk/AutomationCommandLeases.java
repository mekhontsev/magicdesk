package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** A delegated key lives only while its launch owner holds the registration connection. */
final class AutomationCommandLeases<T> implements AutoCloseable {
    private final Map<String, Lease> leases = new LinkedHashMap<>();
    private final Consumer<T> cleanup;
    private boolean closed;

    AutomationCommandLeases(Consumer<T> cleanup) { this.cleanup = cleanup; }

    synchronized Lease create(Socket owner, BooleanSupplier valid, T resource) throws IOException {
        if (closed || leases.size() >= 32) throw new IOException("Command lease limit reached or runtime closed");
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        Lease lease = new Lease(Base64.getUrlEncoder().withoutPadding().encodeToString(secret), owner, valid, resource);
        leases.put(lease.key, lease);
        return lease;
    }

    synchronized Lease acquire(String key, Socket client) throws IOException {
        Lease lease = leases.get(key);
        if (closed || lease == null || lease.closed || !lease.valid.getAsBoolean()) throw new IOException("Command launch access is unavailable");
        lease.clients.add(client);
        return lease;
    }

    final class Lease implements AutoCloseable {
        final String key;
        private final Socket owner;
        private final BooleanSupplier valid;
        private final T resource;
        private final Set<Socket> clients = new HashSet<>();
        private boolean closed;
        private Lease(String key, Socket owner, BooleanSupplier valid, T resource) {
            this.key = key; this.owner = owner; this.valid = valid; this.resource = resource;
        }
        T requireActive() throws IOException {
            synchronized (AutomationCommandLeases.this) {
                if (AutomationCommandLeases.this.closed || closed || !valid.getAsBoolean()) throw new IOException("Command launch access was revoked");
                return resource;
            }
        }
        void release(Socket client) { synchronized (AutomationCommandLeases.this) { clients.remove(client); } }
        @Override public void close() {
            final Set<Socket> connections;
            synchronized (AutomationCommandLeases.this) {
                if (closed) return;
                closed = true; leases.remove(key);
                connections = new HashSet<>(clients); clients.clear();
            }
            ResourceCleanup.run(() -> disconnect(owner),
                    () -> ResourceCleanup.all(connections, AutomationCommandLeases::disconnect, null),
                    () -> cleanup.accept(resource));
        }
    }

    @Override public void close() {
        final List<Lease> owners;
        synchronized (this) { closed = true; owners = List.copyOf(leases.values()); }
        ResourceCleanup.all(owners, Lease::close, null);
    }
    private static void disconnect(Socket socket) {
        try { socket.close(); } catch (IOException ignored) { }
    }
}
