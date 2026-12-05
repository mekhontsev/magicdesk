package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class PhoneTouchpadPreservationTest {
    @Test public void resetSeparatesScopesEvenWhenTheSameTaskIsRequestedAgain() throws Exception {
        var writes = new ArrayList<Integer>();
        var owner = new PhoneTouchpadPreservation(() -> 7, writes::add);
        var old = owner.acquire();
        owner.reset();
        owner.refresh();
        var next = owner.acquire();
        old.close();
        assertEquals(List.of(7, -1, 7), writes);
        next.close();
        assertEquals(List.of(7, -1, 7, -1), writes);
    }

    @Test public void lostAcquireReplyDoesNotStrandProtectionWithoutAnOwner() throws Exception {
        var writes = new ArrayList<Integer>();
        var owner = new PhoneTouchpadPreservation(() -> 7, id -> {
            writes.add(id);
            if (writes.size() == 1) throw new IOException("lost reply");
        });
        assertThrows(IOException.class, owner::acquire);
        owner.refresh();
        assertEquals(List.of(7, -1), writes);
        owner.acquire().close();
        assertEquals(List.of(7, -1, 7, -1), writes);
    }

    @Test public void failedClearIsRetriedWithoutRearmingReleasedTask() throws Exception {
        var writes = new ArrayList<Integer>();
        var owner = new PhoneTouchpadPreservation(() -> 7, id -> {
            writes.add(id);
            if (writes.size() == 2) throw new IOException("lost clear");
        });
        var scope = owner.acquire();
        assertThrows(IOException.class, scope::close);
        owner.refresh();
        owner.refresh();
        assertEquals(List.of(7, -1, -1), writes);
    }
}
