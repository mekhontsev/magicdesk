package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import static org.junit.Assert.*;

public final class HostedClientCommandTest {
    private final OperationResources owner = new OperationResources();
    private final ArrayList<Throwable> results = new ArrayList<>();
    private final HostedClientCommand client = new HostedClientCommand(owner, "Wayland", true,
            (startup, error) -> { assertTrue(startup); results.add(error); });
    private final AtomicInteger closes = new AtomicInteger();

    @Test public void windowLaunchKeepsStderrOutOfTheSessionCatalog() {
        var diagnostics = new HostedLaunchDiagnostics();
        var window = new HostedClientCommand(owner, "X11", true,
                (startup, error) -> results.add(error), null, diagnostics);
        window.complete(23, "not for the event log", null);
        assertEquals("X11 command exited (23)", results.get(0).getMessage());
        try {
            diagnostics.failed(GraphicalProtocol.X11, "command failed");
            var report = new StringBuilder();
            HostedLaunchDiagnostics.appendLocalReport(report);
            assertTrue(report.toString().contains("x11 | command failed | exit=23"));
            assertTrue(report.toString().contains("no stderr received"));
        } finally { HostedLaunchDiagnostics.clear(); }
    }

    @Test public void trackedFailureDoesNotPublishPrivateOutputAsSessionState() {
        var observed = new AtomicInteger();
        var tracked = new HostedClientCommand(owner, "X11", false, (start, cause) -> fail(),
                (exit, output, error) -> {
                    observed.incrementAndGet();
                    assertEquals(7, exit);
                    assertEquals("private output", output);
                });
        tracked.complete(7, "private output", null);
        owner.close();
        assertEquals(1, observed.get());
    }

    @Test public void earlyExitWinsOverChannelCleanupAndLateHandle() {
        var delivery = new CompletableFuture<Void>();
        client.handoff(() -> delivery.completeExceptionally(new IOException("channel closed")), delivery);
        client.start(Runnable::run, done -> {
            done.complete(37, "test-startup-failed", null);
            return closes::incrementAndGet;
        });
        owner.close();
        assertTrue(delivery.isCompletedExceptionally());
        assertEquals(1, closes.get());
        assertEquals(1, results.size());
        assertEquals("Wayland command exited (37): test-startup-failed", results.get(0).getMessage());
    }

    @Test public void failedDeliveryCancelsOnlyItsClientAndRetainsFirstFailure() {
        var delivery = new CompletableFuture<Void>();
        var cause = new IOException("client admission refused");
        client.handoff(closes::incrementAndGet, delivery);
        client.start(Runnable::run, done -> () -> {
            closes.incrementAndGet();
            done.complete(1, "", null);
        });
        delivery.completeExceptionally(cause);
        assertEquals(2, closes.get());
        assertFalse(owner.isClosed());
        assertEquals(java.util.List.of(cause), results);
    }

    @Test public void successfulHandoffIsNotCommandCompletion() {
        client.handoff(closes::incrementAndGet, CompletableFuture.completedFuture(null));
        client.start(Runnable::run, done -> closes::incrementAndGet);
        assertEquals(1, closes.get());
        assertTrue(results.isEmpty());
        client.complete(0, "", null);
        assertEquals(2, closes.get());
        assertEquals(1, results.size());
        assertNull(results.get(0));
    }

    @Test public void brokenCommandHandleCannotStrandConnectionOrResult() {
        var delivery = new CompletableFuture<Void>();
        var error = new IOException("client exited");
        client.handoff(closes::incrementAndGet, delivery);
        client.start(Runnable::run, done -> () -> { throw new IllegalStateException("close failed"); });
        assertThrows(IllegalStateException.class, () -> client.failed(error));
        assertEquals(1, closes.get());
        assertEquals(java.util.List.of(error), results);
        delivery.completeExceptionally(new IOException("late refusal"));
        assertEquals(1, results.size());
    }

    @Test public void cancellationRevokesQueuedDispatchAndLateReports() {
        var tasks = new ArrayList<Runnable>();
        client.start(tasks::add, done -> { throw new AssertionError("ran after cancellation"); });
        owner.close();
        tasks.forEach(Runnable::run);
        client.failed(new IOException("late"));
        assertTrue(results.isEmpty());
    }

    @Test public void dispatchExceptionAndExecutorRejectionAreCommandFailures() {
        var refused = new IllegalStateException("refused");
        client.start(Runnable::run, done -> { throw refused; });
        new HostedClientCommand(owner, "X11", true, (startup, error) -> results.add(error)).start(task -> { throw refused; },
                done -> { throw new AssertionError("rejected dispatch ran"); });
        assertEquals(java.util.List.of(refused, refused), results);
    }

    @Test public void additionalCommandsReportOnlyErrorsBeforeUiDispatch() {
        var error = new IOException("additional client failed");
        HostedClientCommand.Result notify = (startup, failure) -> {
            assertFalse(startup);
            results.add(failure);
        };
        new HostedClientCommand(owner, "X11", false, notify).complete(0, "", null);
        new HostedClientCommand(owner, "Wayland", false, notify).failed(error);
        assertEquals(java.util.List.of(error), results);
    }

    @Test public void onlyTheInitialClientCanAffectTheWindowWait() throws Exception {
        for (String protocol : java.util.List.of("X11", "Wayland")) {
            RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class ShellAccess { static String usefulMessage(Throwable error) { return error.getMessage(); } }
                static class DesktopAutomationEventJournal { static void record(String type, String operation, boolean success, String detail) { } }
                static class Tracker { boolean completed(String id) { return false; } }
                static final Tracker LAUNCHES = new Tracker();
                void reconcileLaunches() { }
                List<Fixture> list() { return List.of(this); }
                boolean application, closed;
                String error = "";
                int changes;
                HostedApplicationLifetime applicationLifetime = new HostedApplicationLifetime();
                String id() { return "session"; }
                boolean stopped() { return closed; }
                void close() { closed=true; }
                void changed() { changes++; }
                void presentationFailed(Throwable failure) { error=failure.getMessage(); changed(); }
                public static void verify() {
                    var retained = new Fixture();
                    retained.commandFinished(true, new IOException("client disconnected"));
                    check(!retained.closed && retained.error.equals("client disconnected") && retained.changes == 1,
                            "startup failure killed retained server or was hidden");
                    retained.commandFinished(false, new IOException("later command failed"));
                    check(!retained.closed && retained.changes == 2 &&
                            retained.applicationLifetime.windowWaitFailure().equals("client disconnected"),
                            "another client's failure killed retained server or replaced launch failure");
                    retained.closed = true;
                    retained.commandFinished(false, new IOException("late"));
                    check(retained.changes == 2, "late result resurrected closed session");
                    var f = new Fixture(); f.application=true;
                    f.commandFinished(false, new IOException("independent error"));
                    check(!f.applicationLifetime.launchFinished(),"unrelated client completed startup");
                    f.applicationLifetime.windows(true,true);
                    f.commandFinished(true, new IOException("late launcher exit"));
                    check(!f.closed && f.applicationLifetime.launchFinished() && f.applicationLifetime.windowWaitFailure().isEmpty(),
                            "launcher killed a live window");
                    f.applicationLifetime.windows(false,false);
                    check(f.applicationLifetime.quiescent(),"failed launcher leaked its empty application session");
                }
                """ + RuntimeSourceFixture.methods(protocol+"Sessions", "commandFinished"), "HostedApplicationLifetime");
        }
    }
}
