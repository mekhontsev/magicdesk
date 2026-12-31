package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicBoolean;

public final class DesktopSelfTestRunStateTest {
    @Test
    public void engineBelongsToAcceptedRunAcrossDiagnosticsAndCleanup() throws Exception {
        long id = DesktopSelfTestRunState.beginRequest("wired", DesktopEngine.MAGICDESK,
                DesktopSelfTestExecutionPolicy.FULL, 100L);
        assertEquals("magicdesk", DesktopSelfTestRunState.snapshot().toJson().getString("engine"));
        assertEquals(id, DesktopSelfTestRunState.startRun(id, "external",
                DesktopSelfTestExecutionPolicy.FULL, 200L));
        DesktopSelfTestRunState.beginCleanup(id);
        DesktopSelfTestRunState.noteWindowedClosed(id, 4);
        assertFalse(DesktopSelfTestRunState.snapshot().cancellationRequested);
        DesktopSelfTestRunState.complete(id, false, true, 300L, "done", 0L);
        var saved = DesktopSelfTestRunState.snapshot().toJson();
        assertEquals("magicdesk", saved.getString("engine"));
        assertEquals("wired", saved.getString("target"));
    }

    @Test public void onlyClosingTheCurrentWindowedHostCancelsItsRun() {
        long id = DesktopSelfTestRunState.beginRequest("phone", DesktopEngine.MAGICDESK,
                DesktopSelfTestExecutionPolicy.FULL, 100L);
        DesktopSelfTestRunState.startRun(id, "phone", DesktopSelfTestExecutionPolicy.FULL, 200L);
        DesktopSelfTestRunState.noteWindowedClosed(id - 1, 0);
        assertFalse(DesktopSelfTestRunState.snapshot().cancellationRequested);
        DesktopSelfTestRunState.noteWindowedClosed(id, 0);
        assertTrue(DesktopSelfTestRunState.snapshot().cancellationRequested);
    }

    @Before
    @After
    public void resetRunState() {
        DesktopSelfTestRunState.resetForTests();
    }

    @Test
    public void lifecycleKeepsCurrentAndLastCompletedStageSeparate() {
        final long runId = DesktopSelfTestRunState.beginRequest(
                "simulated", DesktopSelfTestExecutionPolicy.FULL, 100L);
        assertTrue(runId > 0L);
        assertEquals(DesktopSelfTestRunState.State.STARTING,
                DesktopSelfTestRunState.snapshot().state);

        assertEquals(runId, DesktopSelfTestRunState.startRun(
                runId,
                "simulated",
                DesktopSelfTestExecutionPolicy.FULL,
                200L));
        DesktopSelfTestRunState.stage(runId, "WINDOW-001");
        DesktopSelfTestRunState.checkCompleted(runId, "PRECONDITION-001",
                DesktopSelfTestResult.State.PASS, "Precondition", "ready");

        final DesktopSelfTestRunState.Snapshot running =
                DesktopSelfTestRunState.snapshot();
        assertEquals("WINDOW-001", running.stage);
        assertEquals("PRECONDITION-001", running.lastCompletedStage);

        DesktopSelfTestRunState.beginCleanup(runId);
        DesktopSelfTestRunState.checkCompleted(runId, "CLEANUP-001",
                DesktopSelfTestResult.State.PASS, "Cleanup", "done");
        DesktopSelfTestRunState.complete(
                runId, false, true, 300L, "passed", 250L);

        final DesktopSelfTestRunState.Snapshot completed =
                DesktopSelfTestRunState.snapshot();
        assertEquals(DesktopSelfTestRunState.State.COMPLETED, completed.state);
        assertEquals("COMPLETE", completed.stage);
        assertEquals("CLEANUP-001", completed.lastCompletedStage);
        assertFalse(completed.active());
        assertTrue(completed.terminal());
    }

    @Test public void reportAndLiveStateStayOrderedIfWallClockMovesBackwards() {
        for (long requestedAt : new long[] {100L, 300L}) {
            long runId = DesktopSelfTestRunState.beginRequest("simulated",
                    DesktopSelfTestExecutionPolicy.FULL, requestedAt);
            DesktopSelfTestRunState.startRun(runId, "simulated",
                    DesktopSelfTestExecutionPolicy.FULL, 200L);
            var run = DesktopSelfTestRunState.snapshot();
            var result = new DesktopSelfTestResult(200L, runId);
            result.finish(50L);
            DesktopSelfTestRunState.complete(runId, false, true, 50L, "done", 0L);
            assertEquals(run.startedAtMillis, result.startedAtMillis());
            assertEquals(run.startedAtMillis, DesktopSelfTestRunState.snapshot().completedAtMillis);
        }
        long id = DesktopSelfTestRunState.beginRequest("phone",
                DesktopSelfTestExecutionPolicy.FULL, 900L);
        DesktopSelfTestRunState.complete(id, true, false, 500L, "cancelled", 0L);
        assertEquals(0L, DesktopSelfTestRunState.snapshot().startedAtMillis);
        assertEquals(900L, DesktopSelfTestRunState.snapshot().completedAtMillis);
    }

    @Test
    public void cancellationRequiresTheExactActiveRun() {
        final long runId = DesktopSelfTestRunState.beginRequest(
                "wired", DesktopSelfTestExecutionPolicy.FAIL_FAST, 100L);

        assertEquals(DesktopSelfTestRunState.CancellationStatus.RUN_MISMATCH,
                DesktopSelfTestRunState.requestCancellation(0L));
        assertEquals(DesktopSelfTestRunState.CancellationStatus.RUN_MISMATCH,
                DesktopSelfTestRunState.requestCancellation(runId + 1L));
        assertEquals(DesktopSelfTestRunState.CancellationStatus.ACCEPTED,
                DesktopSelfTestRunState.requestCancellation(runId));
        assertEquals(
                DesktopSelfTestRunState.CancellationStatus.ALREADY_REQUESTED,
                DesktopSelfTestRunState.requestCancellation(runId));

        DesktopSelfTestRunState.startRun(
                runId, "wired", DesktopSelfTestExecutionPolicy.FAIL_FAST, 200L);
        try {
            DesktopSelfTestRunState.checkpoint();
            fail("cancellation checkpoint did not stop the run");
        } catch (DesktopSelfTestRunState.Cancelled expected) {
            assertTrue(DesktopSelfTestRunState.isCancellationRequested());
        }
    }

    @Test
    public void progressSurvivesUiDetachAndRejectsStaleResults() {
        final long runId = DesktopSelfTestRunState.startRun(
                0L, "simulated", DesktopSelfTestExecutionPolicy.FULL, 100L);
        final java.util.concurrent.atomic.AtomicInteger updates =
                new java.util.concurrent.atomic.AtomicInteger();
        final Runnable listener = updates::incrementAndGet;
        DesktopSelfTestRunState.addListener(listener);
        DesktopSelfTestRunState.stage(runId, "WINDOW-001", "Open window");
        final DesktopSelfTestRunState.Snapshot before = DesktopSelfTestRunState.snapshot();
        final DesktopSelfTestResult result = new DesktopSelfTestResult(100L, runId);
        result.add(DesktopSelfTestResult.State.PASS, "API-001", "Input", "ready");
        result.add(DesktopSelfTestResult.State.WARN, "API-002", "Capture", "limited");
        DesktopSelfTestRunState.removeListener(listener);
        result.add(DesktopSelfTestResult.State.FAIL, "API-003", "Window", "missing");
        assertEquals(3, updates.get());
        assertEquals(0, before.progress.passed);
        final DesktopSelfTestRunState.Snapshot after = DesktopSelfTestRunState.snapshot();
        assertEquals("Open window", after.progress.stageLabel);
        assertEquals("WINDOW-001", after.stage);
        assertEquals("API-003", after.lastCompletedStage);
        assertEquals("FAIL", after.progress.lastResult);
        assertEquals("missing", after.progress.lastDetail);
        assertEquals(1, after.progress.passed);
        assertEquals(1, after.progress.warnings);
        assertEquals(1, after.progress.failed);
        DesktopSelfTestRunState.beginCleanup(runId);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, "CLEANUP-001", "Cleanup", "not owned");
        DesktopSelfTestRunState.complete(runId, false, false, 200L, "failed", 200L);
        DesktopSelfTestRunState.startRun(0L, "phone",
                DesktopSelfTestExecutionPolicy.FULL, 300L);
        result.add(DesktopSelfTestResult.State.PASS, "STALE-001", "Old result", "");
        assertEquals(0, DesktopSelfTestRunState.snapshot().progress.passed);
        assertEquals("", DesktopSelfTestRunState.snapshot().lastCompletedStage);
    }

    @Test
    public void failFastPublishesFailureBeforeStopping() {
        final long runId = DesktopSelfTestRunState.startRun(
                0L, "phone", DesktopSelfTestExecutionPolicy.FAIL_FAST, 100L);
        final DesktopSelfTestResult result = new DesktopSelfTestResult(100L, runId);
        result.arm(DesktopSelfTestExecutionPolicy.FAIL_FAST);
        try {
            result.add(DesktopSelfTestResult.State.FAIL, "WINDOW-001", "Window", "missing");
            fail("fail-fast did not stop");
        } catch (DesktopSelfTestResult.StopAfterFirstFailure expected) {
            assertEquals(1, DesktopSelfTestRunState.snapshot().progress.failed);
            assertEquals("WINDOW-001", DesktopSelfTestRunState.snapshot().lastCompletedStage);
        }
    }

    @Test
    public void brokenProgressSubscriberDoesNotInterruptTheTest() {
        DesktopSelfTestRunState.addListener(() -> { throw new IllegalStateException("UI"); });
        final long runId = DesktopSelfTestRunState.startRun(
                0L, "wired", DesktopSelfTestExecutionPolicy.FULL, 100L);
        DesktopSelfTestRunState.checkCompleted(runId, "WINDOW-001",
                DesktopSelfTestResult.State.PASS, "Window", "ready");
        assertEquals(1, DesktopSelfTestRunState.snapshot().progress.passed);
    }

    @Test
    public void preparationCancellationInvokesRegisteredHandler() {
        final long runId = DesktopSelfTestRunState.beginRequest(
                "wireless", DesktopSelfTestExecutionPolicy.FULL, 100L);
        final AtomicBoolean invoked = new AtomicBoolean();
        assertTrue(DesktopSelfTestRunState
                .registerPreparationCancellationHandler(
                        runId, () -> invoked.set(true)));

        assertEquals(DesktopSelfTestRunState.CancellationStatus.ACCEPTED,
                DesktopSelfTestRunState.requestCancellation(runId));
        assertTrue(invoked.get());

        DesktopSelfTestRunState.complete(
                runId, true, true, 200L, "cancelled", 0L);
        assertEquals(DesktopSelfTestRunState.State.CANCELLED,
                DesktopSelfTestRunState.snapshot().state);
    }

    @Test
    public void isolatedDesktopSessionClosureCancelsTheActiveRun() {
        final long runId = DesktopSelfTestRunState.startRun(
                0L, "phone", DesktopSelfTestExecutionPolicy.FULL, 100L);

        DesktopSelfTestRunState.noteDesktopSessionClosed(
                DesktopSessionPolicy.USER, 0);
        DesktopSelfTestRunState.checkpoint();

        DesktopSelfTestRunState.noteDesktopSessionClosed(
                DesktopSessionPolicy.ISOLATED_SELF_TEST, 0);
        assertTrue(DesktopSelfTestRunState.isCancellationRequested());
        assertEquals("desktop session closed on display 0",
                DesktopSelfTestRunState.snapshot().detail);
        try {
            DesktopSelfTestRunState.checkpoint();
            fail("closed desktop session did not stop the run");
        } catch (DesktopSelfTestRunState.Cancelled expected) {
            assertEquals(runId,
                    DesktopSelfTestRunState.snapshot().runId);
        }
    }

    @Test
    public void startupRollbackDoesNotCancelButLaterSessionLossDoes() {
        final long runId = DesktopSelfTestRunState.startRun(
                0L, "wired", DesktopSelfTestExecutionPolicy.FULL, 100L);
        DesktopSelfTestRunState.expectSessionClose(runId, 7);
        DesktopSelfTestRunState.noteDesktopSessionClosed(DesktopSessionPolicy.ISOLATED_SELF_TEST, 7);
        assertFalse(DesktopSelfTestRunState.isCancellationRequested());
        DesktopSelfTestRunState.resumeSessionCloseObservation(runId, 7);
        DesktopSelfTestRunState.noteDesktopSessionClosed(DesktopSessionPolicy.ISOLATED_SELF_TEST, 7);
        assertTrue(DesktopSelfTestRunState.isCancellationRequested());
    }

    @Test
    public void expectedRollbackDoesNotSuppressExplicitStop() {
        final long runId = DesktopSelfTestRunState.startRun(
                0L, "phone", DesktopSelfTestExecutionPolicy.FULL, 100L);
        DesktopSelfTestRunState.expectSessionClose(runId, 0);
        DesktopSelfTestRunState.requestCancellation(runId);
        DesktopSelfTestRunState.noteDesktopSessionClosed(DesktopSessionPolicy.ISOLATED_SELF_TEST, 0);
        DesktopSelfTestRunState.resumeSessionCloseObservation(runId, 0);
        assertTrue(DesktopSelfTestRunState.isCancellationRequested());
        assertEquals("user", DesktopSelfTestRunState.snapshot().cancellationReason);
        assertEquals("cancellation requested", DesktopSelfTestRunState.snapshot().detail);
    }

    @Test
    public void desktopSessionClosureDoesNotCancelCleanup() {
        final long runId = DesktopSelfTestRunState.startRun(
                0L, "simulated", DesktopSelfTestExecutionPolicy.FULL, 100L);
        DesktopSelfTestRunState.beginCleanup(runId);

        DesktopSelfTestRunState.noteDesktopSessionClosed(
                DesktopSessionPolicy.ISOLATED_SELF_TEST, 7);

        assertFalse(DesktopSelfTestRunState.isCancellationRequested());
        DesktopSelfTestRunState.checkpoint();
    }

    @Test
    public void cleanupCannotBeCancelledOrCompletedTwice() {
        final long runId = DesktopSelfTestRunState.startRun(
                0L, "simulated", DesktopSelfTestExecutionPolicy.FULL, 100L);
        DesktopSelfTestRunState.beginCleanup(runId);

        assertEquals(
                DesktopSelfTestRunState.CancellationStatus.CLEANUP_STARTED,
                DesktopSelfTestRunState.requestCancellation(runId));
        DesktopSelfTestRunState.complete(
                runId, false, true, 200L, "passed", 150L);
        DesktopSelfTestRunState.complete(
                runId, true, true, 300L, "late cancellation", 150L);

        assertEquals(DesktopSelfTestRunState.State.COMPLETED,
                DesktopSelfTestRunState.snapshot().state);
        assertEquals("passed", DesktopSelfTestRunState.snapshot().detail);
    }

    @Test
    public void resultUpdatesOnlyItsBoundRun() {
        final long runId = DesktopSelfTestRunState.startRun(
                0L, "phone", DesktopSelfTestExecutionPolicy.FULL, 100L);

        final DesktopSelfTestResult unrelated =
                new DesktopSelfTestResult(100L);
        unrelated.add(DesktopSelfTestResult.State.FAIL,
                "OTHER-001", "Other result", "ignored by run state");
        assertEquals("", DesktopSelfTestRunState.snapshot().lastCompletedStage);

        final DesktopSelfTestResult bound =
                new DesktopSelfTestResult(100L, runId);
        bound.add(DesktopSelfTestResult.State.PASS,
                "PHONE-001", "Bound result", "recorded");
        assertEquals("PHONE-001",
                DesktopSelfTestRunState.snapshot().lastCompletedStage);
    }
}
