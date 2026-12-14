package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.Objects;

/** One policy per setting. Call only from workers; no lock is shared between settings. */
final class TemporarySetting<T> {
    interface Access<T> {
        T read() throws IOException;
        void write(T value) throws IOException;
        void setObserving(boolean enabled);
    }

    interface Preparation { void run() throws IOException; }

    interface Storage<T> {
        SettingChange<T> read() throws IOException;
        void write(SettingChange<T> value) throws IOException;
    }

    private final Access<T> access;
    private final Storage<T> storage;
    private Object owner;
    private T requested;

    TemporarySetting(Access<T> access, Storage<T> storage) {
        this.access = access;
        this.storage = storage;
    }

    // Remember the request separately from ownership. A refresh must not reassert
    // the same policy after the user changed it or the platform rejected it.
    boolean request(Object session, T desired) throws IOException {
        return request(session, desired, () -> {});
    }

    synchronized boolean request(Object session, T desired, Preparation prepare) throws IOException {
        if (owner == session && desired.equals(requested)) return false;
        owner = Objects.requireNonNull(session);
        requested = desired;
        SettingChange<T> prior = storage.read();
        T current = access.read();
        if (current.equals(desired)) {
            if (prior != null && prior.owns(current)) {
                access.setObserving(true);
                if (prior.unconfirmedFrom() != null) storage.write(new SettingChange<>(prior.previous(), current));
            } else if (prior != null) {
                forget();
            }
            return true;
        }
        SettingChange<T> change = SettingChange.begin(prior, current, desired);
        prepare.run();
        access.setObserving(true);
        try {
            storage.write(change);
        } catch (IOException | RuntimeException error) {
            if (prior == null) ResourceCleanup.rollback(error, () -> access.setObserving(false));
            throw error;
        }
        writeAndConfirm(desired);
        SettingChange<T> confirmed = change.confirmed();
        if (confirmed == null) forget();
        else if (confirmed != change) storage.write(confirmed);
        return true;
    }

    synchronized void systemChanged() throws IOException {
        SettingChange<T> change = storage.read();
        if (change != null && !change.owns(access.read())) forget();
    }

    // A previous service instance may finish shutting down after its replacement.
    synchronized void release(Object session) throws IOException {
        if (owner != null && owner != session) return;
        owner = null;
        requested = null;
        SettingChange<T> change = storage.read();
        if (change == null) return;
        if (change.owns(access.read())) writeAndConfirm(change.previous());
        forget();
    }

    synchronized void recover() throws IOException {
        if (owner == null) release(null);
    }

    private void writeAndConfirm(T value) throws IOException {
        access.write(value);
        T actual = access.read();
        if (!actual.equals(value)) throw new IOException(
                "Android did not apply setting: requested=" + value + ", actual=" + actual);
    }

    private void forget() throws IOException {
        storage.write(null);
        access.setObserving(false);
    }
}
