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
        // A command returns as soon as its process exits. Another thread observes socket EOF.
        private final CompletableFuture<Void> released;

        Reservation(boolean external) { released=external ? new CompletableFuture<>() : null; }

        @Override public void close() {
            synchronized (stores) {
                if (reservation != this) return;
                reservation = null;
                prune();
            }
            if (released!=null) released.complete(null);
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

    private interface Admission<T> { T acquire(LinuxFileAccess access) throws IOException; }

    private static <T> T admit(String scope, Admission<T> request) throws IOException {
        CompletableFuture<Void> release;
        synchronized (stores) {
            var access=stores.computeIfAbsent(scope,LinuxFileAccess::new);
            if (access.reservation==null) return request.acquire(access);
            release=access.reservation.released;
        }
        if (release!=null) {
            // EVENT_WAIT: allow the owner thread to deliver command EOF. A live or
            // superseding owner still wins; never wait under the registry lock.
            try { release.get(1,TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting for Linux store",interrupted);
            } catch (ExecutionException | TimeoutException busy) {
                throw new IOException("Linux store in exclusive use",busy);
            }
            synchronized (stores) {
                var access=stores.computeIfAbsent(scope,LinuxFileAccess::new);
                if (access.reservation==null) return request.acquire(access);
            }
        }
        throw new IOException("Linux store in exclusive use");
    }

    static Helper start(String scope, Runnable disconnect) throws IOException {
        return admit(scope,access -> {
            var helper = access.new Helper(disconnect);
            access.helpers.add(helper);
            return helper;
        });
    }

    public static Closeable exclusive(String scope) throws IOException {
        return exclusive(scope,false);
    }

    public static Closeable command(String scope) throws IOException {
        return exclusive(scope,true);
    }

    private static Closeable exclusive(String scope,boolean external) throws IOException {
        record Pending(Reservation reservation, Helper[] idle) {}
        var pending=admit(scope,access -> {
            if (access.helpers.stream().anyMatch(h -> h.active))
                throw new IOException("Linux files are in use");
            var idle = access.helpers.toArray(new Helper[0]);
            access.reservation = access.new Reservation(external);
            for (Helper helper : idle) helper.retired = true;
            return new Pending(access.reservation,idle);
        });
        var idle=pending.idle();
        var reservation=pending.reservation();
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
