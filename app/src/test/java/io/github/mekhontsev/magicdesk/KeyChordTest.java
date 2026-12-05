package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import android.view.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class KeyChordTest {
    private static final class Sink implements KeyChord.Sink {
        final List<String> events = new ArrayList<>();
        boolean failDown, failUp;
        int meta;
        public void key(int action, int key, int meta) {
            events.add(action + ":" + key); this.meta = meta;
            if (key == KeyEvent.KEYCODE_A && (failDown && action == 0 || failUp && action == 1))
                throw new IllegalStateException("dispatch failure");
        }
    }
    @Test public void invalidChordNeverPressesEvenTheFirstKey() {
        var sink = new Sink();
        for (int[] codes : new int[][]{ {}, {29, 29}, {29, 0}, new int[9] })
            assertThrows(IllegalArgumentException.class, () -> KeyChord.dispatch(sink, codes));
        assertTrue(sink.events.isEmpty());
    }
    @Test public void reverseReleaseAndModifierCleanup() {
        var sink = new Sink();
        KeyChord.dispatch(sink, new int[]{KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_A});
        assertEquals(List.of("0:113", "0:29", "1:29", "1:113"), sink.events);
        assertEquals(0, sink.meta);
    }
    @Test public void failedPressStillReleasesEveryKey() {
        var sink = new Sink(); sink.failDown = true;
        assertThrows(IllegalStateException.class, () -> KeyChord.dispatch(sink, new int[]{113, 29}));
        assertEquals(List.of("0:113", "0:29", "1:29", "1:113"), sink.events);
    }
    @Test public void failedReleaseDoesNotLeaveModifierPressed() {
        var sink = new Sink(); sink.failUp = true;
        assertThrows(IllegalStateException.class, () -> KeyChord.dispatch(sink, new int[]{113, 29}));
        assertEquals(List.of("0:113", "0:29", "1:29", "1:113"), sink.events);
    }

    @Test public void repeatedTransportFailureDoesNotSkipRemainingReleases() {
        var releases = new ArrayList<Integer>();
        var disconnected = new IllegalStateException("disconnected");
        var failure = assertThrows(IllegalStateException.class, () ->
                KeyChord.dispatch((action, key, meta) -> {
                    if (action == KeyEvent.ACTION_UP) {
                        releases.add(key);
                        throw disconnected;
                    }
                }, new int[]{113, 59, 29}));
        assertSame(disconnected, failure);
        assertEquals(List.of(29, 59, 113), releases);
    }

    @Test public void uncertainPressRemainsPrimaryWhenReleasesFail() {
        var down = new IllegalArgumentException("press rejected");
        var up = new AssertionError("release rejected");
        var releases = new ArrayList<Integer>();
        var failure = assertThrows(IllegalArgumentException.class, () ->
                KeyChord.dispatch((action, key, meta) -> {
                    if (action == KeyEvent.ACTION_DOWN && key == 59) throw down;
                    if (action == KeyEvent.ACTION_UP) {
                        releases.add(key);
                        if (key == 59) throw up;
                    }
                }, new int[]{113, 59, 29}));
        assertSame(down, failure);
        assertArrayEquals(new Throwable[]{up}, failure.getSuppressed());
        assertEquals(List.of(59, 113), releases);
    }
}
