package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class ShellDesktopTaskOwnershipTest {
    @Test public void freeformResidencyClaimsTasksOnEveryWorkspaceDisplay() {
        for (int display : new int[]{0, 4, 61}) {
            var ownership = new ShellDesktopTaskOwnership();
            ownership.configure(display);
            ownership.observeStandardTaskState(display, display, 41, 1, false, 1);
            ownership.observeStandardTaskState(display, display, 42, 2, false, 1);
            ownership.observeStandardTaskState(display, display, 43, 6, false, 1);
            assertArrayEquals(new int[0], ownership.desktopTaskIds());
            ownership.observeStandardTaskState(display, display, 41, 5, false, 2);
            ownership.observeStandardTaskState(display, display, 44, 5, false, 2);
            assertArrayEquals(new int[]{41, 44}, ownership.desktopTaskIds());
            ownership.observeStandardTaskState(display, display, 41, 1, false, 3);
            ownership.observeStandardTaskState(display, display, 44, 2, false, 3);
            assertArrayEquals(new int[]{41, 44}, ownership.desktopTaskIds());
        }
    }

    @Test public void displayDepartureAndSessionStopReleaseOwnership() {
        var ownership = new ShellDesktopTaskOwnership();
        ownership.configure(4);
        ownership.markDesktopHost(40);
        ownership.observeStandardTaskState(4, 4, 41, 5, false, 1);
        ownership.observeStandardTaskState(4, 0, 42, 5, false, 1);
        ownership.observeStandardTaskState(0, 0, 43, 5, false, 1);
        assertArrayEquals(new int[]{40, 41}, ownership.desktopTaskIds());
        ownership.onTaskDisplayChanged(41, 0);
        assertFalse(ownership.isRememberedDesktopTask(41));
        ownership.observeStandardTaskState(4, 4, 41, 5, false, 2);
        assertTrue(ownership.isRememberedDesktopTask(41));
        ownership.configure(-1);
        ownership.observeStandardTaskState(4, 4, 42, 5, false, 3);
        assertArrayEquals(new int[0], ownership.desktopTaskIds());
        assertFalse(ownership.isDesktopHostTask(40));
    }

    @Test public void hostIdentityAndMembershipSurviveBoundsReconfiguration() {
        var ownership = new ShellDesktopTaskOwnership();
        ownership.configure(0);
        ownership.markDesktopHost(40);
        ownership.markDesktop(41);
        ownership.configure(0);
        assertTrue(ownership.isDesktopHostTask(40));
        assertArrayEquals(new int[]{40, 41}, ownership.desktopTaskIds());
        ownership.forget(40);
        assertFalse(ownership.isDesktopHostTask(40));
        ownership.configure(4);
        assertArrayEquals(new int[0], ownership.desktopTaskIds());
    }

    @Test public void releaseIgnoresPreHandoffSamplesButAllowsNewFreeformResidency() {
        var ownership = new ShellDesktopTaskOwnership();
        ownership.configure(4);
        ownership.markDesktop(41);
        ownership.beginRelease(new int[]{41});
        ownership.observeStandardTaskState(4, 4, 41, 5, false, 10);
        assertFalse(ownership.isRememberedDesktopTask(41));
        ownership.finishRelease(new int[]{41}, 12);
        ownership.observeStandardTaskState(4, 4, 41, 5, false, 11);
        assertFalse(ownership.isRememberedDesktopTask(41));
        ownership.observeStandardTaskState(4, 4, 41, 1, false, 12);
        assertFalse(ownership.isRememberedDesktopTask(41));
        ownership.observeStandardTaskState(4, 4, 41, 5, false, 13);
        assertTrue(ownership.isRememberedDesktopTask(41));
    }

    @Test public void freshFreeformSampleIsAdoptedEvenWithoutIntermediateFullscreenSample() {
        var ownership = new ShellDesktopTaskOwnership();
        ownership.configure(0);
        ownership.markDesktop(41);
        ownership.beginRelease(new int[]{41});
        ownership.finishRelease(new int[]{41}, 12);
        ownership.observeStandardTaskState(0, 0, 41, 5, false, 12);
        assertTrue(ownership.isRememberedDesktopTask(41));
    }

    @Test public void failedReleaseAndExplicitLaunchClearTheAdmissionBarrier() {
        var ownership = new ShellDesktopTaskOwnership();
        ownership.configure(4);
        ownership.markDesktop(41);
        ownership.beginRelease(new int[]{41});
        ownership.markDesktop(41);
        ownership.finishRelease(new int[]{41}, 12);
        assertTrue(ownership.isRememberedDesktopTask(41));
        ownership.forget(41);
        ownership.observeStandardTaskState(4, 4, 41, 5, false, 11);
        assertTrue(ownership.isRememberedDesktopTask(41));
    }

    @Test public void aFramedWindowOfTheDesktopDisplayIsOneOfItsWindows() {
        var ownership = new ShellDesktopTaskOwnership();
        ownership.configure(4);
        ownership.observeStandardTaskState(4, 4, 41, 6, true, 1);
        ownership.observeStandardTaskState(4, 4, 42, 6, false, 1);
        assertArrayEquals(new int[]{41}, ownership.desktopTaskIds());
        // A release that began before a read keeps a framed window out, as a freeform one.
        ownership.beginRelease(new int[]{41});
        ownership.observeStandardTaskState(4, 4, 41, 6, true, 10);
        assertFalse(ownership.isRememberedDesktopTask(41));
        ownership.finishRelease(new int[]{41}, 12);
        ownership.observeStandardTaskState(4, 4, 41, 6, true, 11);
        assertFalse(ownership.isRememberedDesktopTask(41));
        ownership.observeStandardTaskState(4, 4, 41, 6, true, 12);
        assertTrue(ownership.isRememberedDesktopTask(41));
    }

    @Test public void aTransferKeepsItsClaimWhileItsSourceStillReportsTheTask() {
        var ownership = new ShellDesktopTaskOwnership();
        ownership.configure(4);
        ownership.beginArrival(41);
        assertTrue(ownership.isRememberedDesktopTask(41));
        // Preparing the task on its source moves it to the front there.
        ownership.onTaskDisplayChanged(41, 0);
        ownership.observeStandardTaskState(0, 0, 41, 1, false, 1);
        assertTrue(ownership.isRememberedDesktopTask(41));
        ownership.finishArrival(41, true);
        assertArrayEquals(new int[]{41}, ownership.desktopTaskIds());
        // Once it arrived, a move elsewhere is a departure again.
        ownership.onTaskDisplayChanged(41, 0);
        assertFalse(ownership.isRememberedDesktopTask(41));

        ownership.beginArrival(42);
        ownership.onTaskDisplayChanged(42, 0);
        ownership.finishArrival(42, false);
        assertFalse(ownership.isRememberedDesktopTask(42));

        // A task that went away during its transfer stays gone.
        ownership.beginArrival(43);
        ownership.forget(43);
        ownership.finishArrival(43, true);
        assertFalse(ownership.isRememberedDesktopTask(43));
        ownership.beginArrival(44);
        ownership.configure(5);
        ownership.configure(4);
        ownership.markDesktop(44);
        ownership.onTaskDisplayChanged(44, 0);
        assertFalse("another session's transfer protected a task",
                ownership.isRememberedDesktopTask(44));
    }

    @Test public void rememberedIdentityStillRequiresTheOwningDisplay() {
        assertTrue(ShellDesktopTaskOwnership.isDesktopOwnedTask(true, true));
        assertFalse(ShellDesktopTaskOwnership.isDesktopOwnedTask(true, false));
        assertFalse(ShellDesktopTaskOwnership.isDesktopOwnedTask(false, true));
        assertFalse(ShellDesktopTaskOwnership.isDesktopOwnedTask(false, false));
    }
}
