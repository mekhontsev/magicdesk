package io.github.mekhontsev.magicdesk;

import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** An observer cannot cancel its publisher's operation or starve other subscribers. */
final class ObserverDelivery {
    private static final Logger LOG = Logger.getLogger("MagicDeskObservers");

    private ObserverDelivery() { }

    static void notify(Runnable listener) {
        try { listener.run(); }
        catch (RuntimeException error) { failed(error); }
    }

    static <T> void notify(Consumer<T> listener, T value) {
        try { listener.accept(value); }
        catch (RuntimeException error) { failed(error); }
    }

    private static void failed(RuntimeException error) {
        LOG.log(Level.WARNING, "Observer failed", error);
    }
}
