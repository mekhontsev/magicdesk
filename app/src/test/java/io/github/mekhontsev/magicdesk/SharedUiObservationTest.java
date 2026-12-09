package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import static org.junit.Assert.*;

public final class SharedUiObservationTest {
    @Test public void visibleConsumersShareSourceAndOldEventsCannotCrossReopen() {
        var starts = new AtomicInteger();
        var stops = new AtomicInteger();
        var writer = new AtomicReference<Consumer<Integer>>();
        var status = new SharedUiObservation<Integer>((scope, publish) -> {
            scope.acquire(starts::incrementAndGet, stops::incrementAndGet);
            writer.set(publish);
            publish.accept(1);
        });
        var tray = new UiSubscriptions();
        var panel = new UiSubscriptions();
        var first = new ArrayList<Integer>();
        var second = new ArrayList<Integer>();
        tray.start(s -> status.observe(s, first::add));
        writer.get().accept(2);
        panel.start(s -> status.observe(s, second::add));
        var old = writer.get();
        old.accept(2);
        tray.stop();
        old.accept(3);
        assertEquals(List.of(1, 2), first);
        assertEquals(List.of(2, 3), second);
        assertEquals(1, starts.get());
        assertEquals(0, stops.get());
        panel.stop();
        assertEquals(1, stops.get());
        panel.start(s -> status.observe(s, second::add));
        old.accept(99);
        assertEquals(List.of(2, 3, 1), second);
        panel.stop();
        assertEquals(2, stops.get());
    }
}
