package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Single-threaded demand registry. Detached artwork is bounded; active consumers stay pinned. */
final class ApplicationIconCache<K, T> {
    interface Loader<K, T> { void load(List<K> keys, Consumer<Map<K, T>> complete); }

    private final int batchSize, retained;
    private final Loader<K, T> loader;
    private final Consumer<Runnable> dispatch;
    private final Map<K, List<Subscription>> consumers = new LinkedHashMap<>();
    private final LinkedHashMap<K, T> values = new LinkedHashMap<>(16, .75f, true);
    private volatile Map<K, T> snapshot = Map.of();
    private long generation, sequence, inFlight;
    private boolean queued;

    ApplicationIconCache(int batchSize, int retained, Loader<K, T> loader, Consumer<Runnable> dispatch) {
        if (batchSize < 1 || retained < 0) throw new IllegalArgumentException("Invalid icon cache limits");
        this.batchSize = batchSize;
        this.retained = retained;
        this.loader = loader;
        this.dispatch = dispatch;
    }

    Map<K, T> snapshot() { return snapshot; }

    Runnable subscribe(K key, Runnable changed) {
        return attach(new Subscription(key, changed));
    }

    Runnable request(K key, Consumer<T> complete) {
        if (values.containsKey(key)) {
            ObserverDelivery.notify(complete, values.get(key));
            return () -> { };
        }
        var subscription = new Subscription(key, null);
        subscription.callback = () -> {
            if (!values.containsKey(key)) return;
            T value = values.get(key);
            subscription.close();
            complete.accept(value);
        };
        return attach(subscription);
    }

    private Runnable attach(Subscription subscription) {
        K key = subscription.key;
        consumers.computeIfAbsent(key, ignored -> new ArrayList<>()).add(subscription);
        try {
            if (values.get(key) == null && !values.containsKey(key)) enqueue();
        } catch (RuntimeException error) {
            subscription.close();
            throw error;
        }
        return subscription::close;
    }

    private final class Subscription {
        final K key;
        Runnable callback;
        Subscription(K key, Runnable callback) { this.key = key; this.callback = callback; }
        void notifyChange() { if (callback != null) ObserverDelivery.notify(callback); }
        void close() {
            if (callback == null) return;
            callback = null;
            var listeners = consumers.get(key);
            listeners.remove(this);
            if (listeners.isEmpty()) consumers.remove(key);
            if (trim()) publish();
        }
    }

    void reset() {
        generation++;
        inFlight = 0;
        values.clear();
        snapshot = Map.of();
        var listeners = consumers.values().stream().flatMap(List::stream).toList();
        listeners.forEach(Subscription::notifyChange);
        enqueue();
    }

    private void enqueue() {
        if (queued || inFlight != 0 || consumers.isEmpty()) return;
        queued = true;
        try { dispatch.accept(() -> { queued = false; loadNext(); }); }
        catch (RuntimeException error) { queued = false; throw error; }
    }

    private void loadNext() {
        if (inFlight != 0) return;
        var batch = consumers.keySet().stream().filter(key -> !values.containsKey(key)).limit(batchSize).toList();
        if (batch.isEmpty()) return;
        long epoch = generation, request = ++sequence;
        inFlight = request;
        Consumer<Map<K, T>> complete = result -> {
            if (epoch != generation || request != inFlight) return;
            inFlight = 0;
            // Misses and read failures are bounded to this source epoch; refresh/reconnect retries them.
            for (K key : batch) values.put(key, result.get(key));
            trim();
            publish();
            for (K key : batch) for (var listener : List.copyOf(consumers.getOrDefault(key, List.of())))
                listener.notifyChange();
            enqueue();
        };
        try { loader.load(batch, complete); }
        catch (RuntimeException error) { complete.accept(Map.of()); }
    }

    private boolean trim() {
        int idle = 0;
        for (K key : values.keySet()) if (!consumers.containsKey(key)) idle++;
        boolean changed = false;
        for (var iterator = values.keySet().iterator(); idle > retained && iterator.hasNext();) {
            if (!consumers.containsKey(iterator.next())) { iterator.remove(); idle--; changed = true; }
        }
        return changed;
    }

    private void publish() { snapshot = Collections.unmodifiableMap(new LinkedHashMap<>(values)); }
}
