package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * One UI-thread catalog source; readers retain the last successful immutable result. A result
 * equal to the current one keeps the current list, so subscribers comparing identity do not
 * rebuild their views.
 */
final class ApplicationCatalogSource<T> {
    record Snapshot<T>(List<T> entries, boolean ready, boolean loading, String error) { }
    interface Completion<T> {
        void publish(List<T> entries, String error, boolean available);
        default void complete(List<T> entries, String error) { publish(entries, error, error.isEmpty()); }
        default void partial(List<T> entries, String error) { publish(entries, error, true); }
    }
    interface Loader<T> { void load(Completion<T> complete); }

    private final Loader<T> loader;
    private final Runnable changed;
    private final LongSupplier clock;
    private final List<Consumer<Snapshot<T>>> waiting = new ArrayList<>();
    private Snapshot<T> snapshot = new Snapshot<>(List.of(), false, false, "");
    private long requestGeneration, revision;
    private long readStarted = Long.MIN_VALUE;
    private boolean dirty = true;

    ApplicationCatalogSource(Loader<T> loader, Runnable changed) {
        this(loader, changed, () -> System.nanoTime() / 1_000_000);
    }

    /** {@code clock} is a monotonic millisecond clock. */
    ApplicationCatalogSource(Loader<T> loader, Runnable changed, LongSupplier clock) {
        this.loader = loader;
        this.changed = changed;
        this.clock = clock;
    }

    Snapshot<T> snapshot() { return snapshot; }

    void ensureLoaded() {
        if (dirty || !snapshot.ready()) refresh(null);
    }

    void invalidate() { dirty = true; revision++; }

    /**
     * Re-reads a ready, idle source in the background when its latest read started at least
     * {@code maxAgeMillis} ago. Callers invoke this on a user event; it never schedules itself.
     */
    boolean revalidate(long maxAgeMillis) {
        if (!snapshot.ready() || snapshot.loading()
                || readStarted != Long.MIN_VALUE && clock.getAsLong() - readStarted < maxAgeMillis) return false;
        refresh(null);
        return true;
    }

    void reset(String error) {
        requestGeneration++;
        revision++;
        dirty = true;
        snapshot = new Snapshot<>(List.of(), false, false, error);
        finishWaiters(new Snapshot<>(List.of(), false, false,
                error.isEmpty() ? "Application catalog identity changed" : error));
        ObserverDelivery.notify(changed);
    }

    void refresh(Consumer<Snapshot<T>> complete) {
        if (complete != null) waiting.add(complete);
        if (snapshot.loading()) return;
        final long request = ++requestGeneration, requestedRevision = revision;
        dirty = false;
        readStarted = clock.getAsLong();
        snapshot = new Snapshot<>(snapshot.entries(), snapshot.ready(), true, "");
        ObserverDelivery.notify(changed);
        if (request != requestGeneration) return;
        try {
            loader.load((entries, error, available) -> complete(request, requestedRevision, entries, error, available));
        } catch (RuntimeException error) {
            complete(request, requestedRevision, List.of(), error.toString(), false);
        }
    }

    private void complete(long request, long requestedRevision, List<T> entries, String error, boolean available) {
        if (request != requestGeneration || !snapshot.loading()) return;
        if (requestedRevision != revision) {
            snapshot = new Snapshot<>(snapshot.entries(), snapshot.ready(), false, "");
            refresh(null);
            return;
        }
        dirty = !error.isEmpty();
        snapshot = available
                ? new Snapshot<>(snapshot.ready() && entries.equals(snapshot.entries())
                        ? snapshot.entries() : List.copyOf(entries), true, false, error)
                : new Snapshot<>(snapshot.entries(), snapshot.ready(), false, error);
        finishWaiters(snapshot);
        ObserverDelivery.notify(changed);
    }

    private void finishWaiters(Snapshot<T> result) {
        final var callbacks = List.copyOf(waiting);
        waiting.clear();
        for (var callback : callbacks) ObserverDelivery.notify(callback, result);
    }
}
