package io.github.mekhontsev.magicdesk.documents;

import java.io.Closeable;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Coordinates only this APK's optional file helpers. Shroot owns the actual store lock. */
public final class LinuxFileAccess {
    private static final HashMap<String, LinuxFileAccess> stores = new HashMap<>();
    private final HashSet<Helper> helpers = new HashSet<>();
    private final String scope;
    private Reservation reservation;

    private LinuxFileAccess(String scope) { this.scope = scope; }

    private void prune() {
        if (reservation == null && helpers.isEmpty()) stores.remove(scope, this);
    }

    private final class Reservation implements Closeable {
        @Override public void close() {
            synchronized (stores) {
                if (reservation != this) return;
                reservation = null;
                prune();
            }
        }
    }

    /** Registered before launch, retained through process exit, including idle expiry. */
    final class Helper {
        private final Runnable disconnect;
        private final CompletableFuture<Void> exited = new CompletableFuture<>();
        private boolean active = true, retired;

        private Helper(Runnable disconnect) { this.disconnect = disconnect; }

        boolean resume() {
            synchronized (stores) {
                if (retired) return false;
                active = true;
                return true;
            }
        }

        void idle() {
            synchronized (stores) { active = false; }
        }

        void exited() {
            synchronized (stores) {
                retired = true;
                helpers.remove(this);
                prune();
            }
            exited.complete(null);
        }
    }

    static Helper start(String scope, Runnable disconnect) throws IOException {
        synchronized (stores) {
            var access = stores.computeIfAbsent(scope, LinuxFileAccess::new);
            if (access.reservation != null) throw new IOException("Linux store in exclusive use");
            var helper = access.new Helper(disconnect);
            access.helpers.add(helper);
            return helper;
        }
    }

    public static Closeable exclusive(String scope) throws IOException {
        Reservation reservation;
        Helper[] idle;
        synchronized (stores) {
            var access = stores.computeIfAbsent(scope, LinuxFileAccess::new);
            if (access.reservation != null || access.helpers.stream().anyMatch(h -> h.active))
                throw new IOException("Linux files are in use");
            idle = access.helpers.toArray(new Helper[0]);
            reservation = access.reservation = access.new Reservation();
            for (Helper helper : idle) helper.retired = true;
        }
        try {
            if (idle.length != 0) {
                var exits = new CompletableFuture<?>[idle.length];
                for (int i = 0; i < idle.length; i++) {
                    idle[i].disconnect.run();
                    exits[i] = idle[i].exited;
                }
                // EVENT_WAIT: idle helpers must exit before native admission; expiry fails this operation.
                CompletableFuture.allOf(exits).get(10, TimeUnit.SECONDS);
            }
            return reservation;
        } catch (InterruptedException | ExecutionException | TimeoutException failed) {
            reservation.close();
            if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IOException("Linux file helpers did not exit", failed);
        } catch (RuntimeException | Error failure) {
            reservation.close();
            throw failure;
        }
    }
}
