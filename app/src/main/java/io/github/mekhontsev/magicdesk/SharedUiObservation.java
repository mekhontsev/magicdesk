package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** One main-thread source shared by visible controls. No observers means no cached state. */
final class SharedUiObservation<T> {
    private final BiConsumer<UiSubscriptions.Scope, Consumer<T>> register;
    private final UiSubscriptions source = new UiSubscriptions();
    private final List<Consumer<T>> observers = new ArrayList<>();
    private boolean known;
    private T value;

    SharedUiObservation(BiConsumer<UiSubscriptions.Scope, Consumer<T>> register) {
        this.register = register;
    }

    void observe(UiSubscriptions.Scope lifetime, Consumer<T> observer) {
        Consumer<T> delivery = next -> { if (lifetime.isActive()) observer.accept(next); };
        lifetime.acquire(() -> observers.add(delivery), () -> {
            observers.remove(delivery);
            if (observers.isEmpty()) {
                known = false;
                value = null;
                source.stop();
            }
        });
        if (!lifetime.isActive()) return;
        if (source.isActive()) {
            if (known) delivery.accept(value);
        } else {
            source.start(scope -> register.accept(scope, next -> {
                if (!scope.isActive() || (known && Objects.equals(value, next))) return;
                known = true;
                value = next;
                for (var callback : List.copyOf(observers)) callback.accept(next);
            }));
        }
    }
}
