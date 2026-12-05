package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class WindowTransitionLogDiagnosticsTest {
    @Test public void displayReferencesUseACompleteFieldAndId() {
        String prefix = "10.500 1 E TransitionChain: ";
        for (String other : new String[]{"display=19", "Display{#10 state=ON}", "mydisplay=1"}) {
            assertFalse(other, WindowTransitionLogDiagnostics.parse(prefix + other, 10_500, 1).testDisplayReferenced);
        }
        assertTrue(WindowTransitionLogDiagnostics.parse(prefix + "display=10, display=1)", 10_500, 1).testDisplayReferenced);
        assertFalse(WindowTransitionLogDiagnostics.parse(prefix + "display=1", 10_500, -1).testDisplayReferenced);
    }

    @Test public void readsFromExactMillisecondAndMarksOnlyActualOverflow() {
        assertTrue(WindowTransitionLogDiagnostics.logCommand(10_005).contains(" -T 10.005 -m 513 "));
        String line = "10.006 1 E TransitionChain: Mismatch between current collecting\n";
        String atLimit = line.repeat(512);
        assertFalse(WindowTransitionLogDiagnostics.parse(atLimit, 10_005, 1).truncated);
        var overflow = WindowTransitionLogDiagnostics.parse(atLimit + line, 10_005, 1);
        assertTrue(overflow.truncated);
        assertEquals(512, overflow.mismatchCount);
    }
    @Test
    public void reportsOwnershipErrorsWithinSelfTestInterval() {
        final WindowTransitionLogDiagnostics.Snapshot snapshot =
                WindowTransitionLogDiagnostics.parse(
                        "1787815110.006  5538 E ShellTransitions: "
                                + "Got transitionReady for non-pending transition x\n"
                                + "1787815119.369  3420 E TransitionChain: "
                                + "Mismatch between current collecting\n"
                                + "1787815119.369  3420 E TransitionChain: "
                                + "container=Display{#19 state=ON}\n"
                                + "1787815119.369  3420 E TransitionChain: "
                                + "io.github.mekhontsev.magicdesk\n"
                                + "1787815120.000  3420 E TransitionChain: "
                                + "Can't collect into a chain with no transition\n",
                        1_787_815_109_000L,
                        19);

        assertEquals(3, snapshot.errorCount());
        assertEquals(1, snapshot.nonPendingCount);
        assertEquals(1, snapshot.mismatchCount);
        assertEquals(1, snapshot.emptyChainCount);
        assertTrue(snapshot.testDisplayReferenced);
        assertTrue(snapshot.magicDeskReferenced);
    }

    @Test
    public void ignoresOwnershipErrorsBeforeSelfTestInterval() {
        final WindowTransitionLogDiagnostics.Snapshot snapshot =
                WindowTransitionLogDiagnostics.parse(
                        "1787815110.006  5538 E ShellTransitions: "
                                + "Got transitionReady for non-pending transition x\n",
                        1_787_815_111_000L,
                        19);

        assertEquals(0, snapshot.errorCount());
        assertFalse(snapshot.testDisplayReferenced);
        assertFalse(snapshot.magicDeskReferenced);
    }
}
