package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class DesktopDensitySessionTest {
    private static final int SYSTEM = DesktopDensitySession.SYSTEM;

    @Test public void inactiveAndSystemRequestsDoNotChangeTheScreen() throws Exception {
        final Fixture f = new Fixture(SYSTEM);
        f.session.update(356, false, false);
        f.session.update(SYSTEM, true, false);
        assertTrue(f.writes.isEmpty());
        assertNull(f.pending);
    }

    @Test public void desktopDensityIsRestoredWhenDesktopLeaves() throws Exception {
        final Fixture f = new Fixture(SYSTEM);
        f.session.update(356, true, false);
        assertEquals(356, f.current);
        assertEquals(new DesktopDensitySession.Override(SYSTEM, 356), f.pending);
        f.session.update(356, true, false); // ordinary refresh
        f.session.update(SYSTEM, false, false);
        assertEquals(List.of(356, SYSTEM), f.writes);
        assertNull(f.pending);
    }

    @Test public void userOverrideBeforeDesktopIsTheOneRestored() throws Exception {
        final Fixture f = new Fixture(380);
        f.session.update(316, true, false);
        f.session.update(340, true, true); // density controls
        assertEquals(380, f.pending.previous());
        f.session.update(SYSTEM, false, false);
        assertEquals(List.of(316, 340, 380), f.writes);
        assertNull(f.pending);
    }

    @Test public void systemChoiceDuringDesktopRestoresAndLaterChoiceStillReturns() throws Exception {
        final Fixture f = new Fixture(SYSTEM);
        f.session.update(316, true, false);
        f.session.update(SYSTEM, true, true);
        assertEquals(SYSTEM, f.current);
        assertNull(f.pending);
        f.session.update(SYSTEM, true, false);
        f.session.update(340, true, true);
        f.session.update(340, false, false);
        assertEquals(List.of(316, SYSTEM, 340, SYSTEM), f.writes);
    }

    @Test public void alreadySelectedDensityIsNotOwned() throws Exception {
        final Fixture f = new Fixture(356);
        f.session.update(356, true, false);
        assertNull(f.pending);
        f.session.update(356, false, false);
        assertTrue(f.writes.isEmpty());
        assertEquals(356, f.current);
    }

    @Test public void userChangeDuringDesktopIsNeitherReassertedNorUndone() throws Exception {
        final Fixture f = new Fixture(SYSTEM);
        f.session.update(316, true, false);
        f.current = 400; // Android display size settings
        f.session.update(316, true, false);
        f.session.update(316, false, false);
        assertEquals(List.of(316), f.writes);
        assertEquals(400, f.current);
        assertNull(f.pending);
    }

    @Test public void explicitChoiceAfterUserChangeReturnsToTheirNewDensity() throws Exception {
        final Fixture f = new Fixture(SYSTEM);
        f.session.update(316, true, false);
        f.current = 400;
        f.session.update(316, true, true);
        assertEquals(400, f.pending.previous());
        f.session.update(316, false, false);
        assertEquals(400, f.current);
    }

    @Test public void nextProcessRestoresPendingDensityWithoutDesktop() throws Exception {
        final Fixture f = new Fixture(SYSTEM);
        f.session.update(316, true, false);
        f.restart();
        f.session.update(SYSTEM, false, false);
        assertEquals(SYSTEM, f.current);
        assertNull(f.pending);
    }

    @Test public void recoveredDesktopKeepsItsJournal() throws Exception {
        final Fixture f = new Fixture(SYSTEM);
        f.session.update(316, true, false);
        f.restart();
        f.session.update(316, true, false);
        assertEquals(List.of(316), f.writes);
        assertEquals(new DesktopDensitySession.Override(SYSTEM, 316), f.pending);
        f.session.update(SYSTEM, false, false);
        assertEquals(SYSTEM, f.current);
    }

    @Test public void failedJournalCannotChangeTheScreen() {
        final Fixture f = new Fixture(SYSTEM);
        f.failStorage = true;
        assertThrows(IOException.class, () -> f.session.update(316, true, false));
        assertTrue(f.writes.isEmpty());
        assertNull(f.pending);
    }

    @Test public void lostWriteReplyRemainsRecoverable() throws Exception {
        final Fixture f = new Fixture(SYSTEM);
        f.failAfterWrite = true;
        assertThrows(IOException.class, () -> f.session.update(316, true, false));
        assertNotNull(f.pending);
        f.failAfterWrite = false;
        f.restart();
        f.session.update(SYSTEM, false, false);
        assertEquals(SYSTEM, f.current);
    }

    @Test public void refusedWriteIsRetriedByTheNextRefresh() throws Exception {
        final Fixture f = new Fixture(SYSTEM);
        f.ignoreWrite = true;
        assertThrows(IOException.class, () -> f.session.update(316, true, false));
        f.ignoreWrite = false;
        assertTrue("A refresh must retry a request that failed", f.session.update(316, true, false));
        assertEquals(316, f.current);
        assertFalse("An applied request is not reasserted", f.session.update(316, true, false));
        assertTrue(f.session.update(SYSTEM, false, false));
        assertEquals(SYSTEM, f.current);
        assertNull(f.pending);
    }

    @Test public void refusedReplacementStillRestoresTheOriginalAfterRestart() throws Exception {
        final Fixture f = new Fixture(380);
        f.session.update(316, true, false);
        f.ignoreWrite = true;
        assertThrows(IOException.class, () -> f.session.update(340, true, true));
        f.restart();
        f.ignoreWrite = false;
        f.session.update(SYSTEM, false, false);
        assertEquals(380, f.current);
        assertNull(f.pending);
    }

    @Test public void successfulReplacementDoesNotOwnTheOldChoice() throws Exception {
        final Fixture f = new Fixture(380);
        f.session.update(316, true, false);
        f.session.update(340, true, true);
        f.current = 316; // Android settings, after the completed replacement
        f.restart();
        f.session.update(SYSTEM, false, false);
        assertEquals(316, f.current);
        assertNull(f.pending);
    }

    @Test public void failedRestoreKeepsItsJournalUntilARetrySucceeds() throws Exception {
        final Fixture f = new Fixture(SYSTEM);
        f.session.update(316, true, false);
        f.ignoreWrite = true;
        assertThrows(IOException.class, () -> f.session.update(SYSTEM, false, false));
        assertEquals(316, f.current);
        assertEquals(new DesktopDensitySession.Override(SYSTEM, 316), f.pending);
        f.ignoreWrite = false;
        assertTrue(f.session.update(SYSTEM, false, false));
        assertEquals(SYSTEM, f.current);
        assertNull(f.pending);
        assertEquals(List.of(316, SYSTEM, SYSTEM), f.writes);
    }

    @Test public void readFailureDoesNotDiscardRecovery() throws Exception {
        final Fixture f = new Fixture(SYSTEM);
        f.session.update(316, true, false);
        f.failRead = true;
        assertThrows(IOException.class, () -> f.session.update(SYSTEM, false, false));
        assertNotNull(f.pending);
        f.failRead = false;
        f.session.update(SYSTEM, false, false);
        assertEquals(SYSTEM, f.current);
    }

    @Test public void invalidChoiceDoesNotReachTheDisplay() {
        assertThrows(IllegalArgumentException.class, () -> new Fixture(SYSTEM).session.update(-1, true, true));
        assertEquals(DesktopPreferences.SYSTEM_DESKTOP_DPI, SYSTEM);
    }

    private static final class Fixture implements DesktopDensitySession.Access {
        int current;
        DesktopDensitySession.Override pending;
        DesktopDensitySession session;
        final List<Integer> writes = new ArrayList<>();
        boolean failRead, failStorage, failAfterWrite, ignoreWrite;

        Fixture(final int current) { this.current = current; restart(); }
        void restart() {
            session = new DesktopDensitySession(this, new DesktopDensitySession.Storage() {
                @Override public DesktopDensitySession.Override read() { return pending; }
                @Override public void write(final DesktopDensitySession.Override value) throws IOException {
                    if (failStorage) throw new IOException("storage failed");
                    pending = value;
                }
            });
        }
        @Override public int read() throws IOException {
            if (failRead) throw new IOException("read failed");
            return current;
        }
        @Override public void write(final int dpi) throws IOException {
            assertNotNull("write-ahead journal required", pending);
            writes.add(dpi);
            if (!ignoreWrite) current = dpi;
            if (failAfterWrite) throw new IOException("lost reply");
        }
    }
}
