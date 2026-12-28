package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class DesktopTaskObservationProviderTest {
    @Test public void aBurstDuringAReadOnlyRequestsOneFreshFollowUpEvenAfterFailure() throws Exception {
        verify("""
                f.requestSnapshot();
                for (int i = 0; i < 40; i++) f.requestSnapshot();
                check(TaskRepository.reads == 1, "refresh backlog");
                TaskRepository.reply.accept(new TaskRepository.Snapshot(List.of(), false, "unavailable"));
                check(TaskRepository.reads == 2, "lost refresh after failure");
                var fresh = new TaskRepository.Snapshot(List.of(42), true, "");
                TaskRepository.reply.accept(fresh);
                check(TaskRepository.reads == 2 && f.observedTaskSnapshot(4) == fresh, "follow-up did not settle");
                f.requestSnapshot();
                f.requestSnapshot();
                f.clearDesktopOwnership();
                TaskRepository.reply.accept(fresh);
                check(TaskRepository.reads == 3 && f.observedTaskSnapshot(4) == null, "obsolete work survived");
                """);
    }

    @Test public void lossOfObservationRevokesEvenAnEmptyConfirmedWorkspaceOnce() throws Exception {
        verify("""
                var empty = new TaskRepository.Snapshot(List.of(), List.of(), true);
                f.publishTaskObservation(empty);
                f.publishWorkspaceTasks(empty, empty);
                check(host.catalog.available(), "confirmed empty was unknown");
                f.publishTaskObservation(null);
                check(!host.catalog.available() && host.updates == 2, "shell retained a confirmed workspace");
                f.publishTaskObservation(null);
                check(host.updates == 2, "repeated loss republished");
                """);
    }

    @Test public void membershipAndWatcherLossRevokeActionsUntilAConfirmedProjectionReturns() throws Exception {
        verify("""
                var display = new TaskRepository.Snapshot(List.of(41, 42), List.of(), true);
                var owned = new TaskRepository.Snapshot(List.of(42), List.of(), true);
                var unknown = new TaskRepository.Snapshot(List.of(), List.of(), false);
                f.publishTaskObservation(display);
                f.publishWorkspaceTasks(display, owned);
                long id = host.catalog.snapshot().get(0).id();
                check(host.raw == display && host.catalog.snapshot().size() == 1, "lost display vs workspace scope");
                check(f.mLatestTasks == owned.tasks, "duplicated immutable workspace tasks");
                f.publishWorkspaceTasks(null, unknown);
                check(f.observedTaskSnapshot(4) == display, "membership loss invalidated the raw display");
                check(!host.catalog.request(id, ShellTaskCatalog.Action.CLOSE) && f.mLatestTasks == null, "old action survived");
                f.publishWorkspaceTasks(display, owned);
                check(host.catalog.request(id, ShellTaskCatalog.Action.ACTIVATE), "confirmed membership did not restore");
                f.mTaskWatcherReady = false;
                f.clearDesktopOwnership();
                check(!host.catalog.request(id, ShellTaskCatalog.Action.CLOSE), "disconnected handle remained actionable");
                f.mTaskWatcherReady = true;
                check(!host.catalog.available() && f.observedTaskSnapshot(4) == null, "mere reconnect restored actions");
                f.publishTaskObservation(display);
                f.publishWorkspaceTasks(display, owned);
                check(host.catalog.available() && host.updates == 5, "missing restored publication");
                """);
    }

    @Test public void pendingQueryCannotResurrectTasksAfterWatcherReplacement() throws Exception {
        verify("""
                var old = new TaskRepository.Snapshot(List.of(9), List.of(), true);
                f.requestSnapshot();
                var previous = TaskRepository.reply;
                f.clearDesktopOwnership();
                f.requestSnapshot();
                previous.accept(old);
                check(f.observedTaskSnapshot(4) == null, "prior watcher reply became authoritative");
                TaskRepository.reply.accept(old);
                check(f.observedTaskSnapshot(4) == old, "replacement watcher reply was discarded");
                """);
    }

    @Test
    public void publishesFullObservationAndTreatsUnavailableAsUnknown() throws Exception {
        verify("""
                    check(f.observedTaskSnapshot(4) == null, "unobserved desktop became empty");
                    TaskRepository.Snapshot full = new TaskRepository.Snapshot(List.of(41, 42), List.of(10), true);
                    f.publishTaskObservation(full);
                    check(f.observedTaskSnapshot(4) == full, "provider filtered or replaced full observation");
                    check(f.observedTaskSnapshot(0) == null, "observation escaped active display scope");
                    f.publishTaskObservation(new TaskRepository.Snapshot(List.of(), List.of(), false));
                    check(f.observedTaskSnapshot(4) == null, "unavailable observation became empty or retained old tasks");
                    f.publishTaskObservation(full); f.mTaskWatcherReady = false;
                    check(f.observedTaskSnapshot(4) == null, "shell loss retained usable observation");
                    f.publishTaskObservation(full); f.mTaskWatcherReady = true;
                    check(f.observedTaskSnapshot(4) == null, "disconnected publication survived reconnect");
                    f.publishTaskObservation(full); f.mRunning = false;
                    check(f.observedTaskSnapshot(4) == null, "stopped desktop retained usable observation");
                """);
    }

    @Test
    public void restoredIdenticalSnapshotWakesOncePerAvailabilityChange() throws Exception {
        verify("""
                TaskRepository.Snapshot full = new TaskRepository.Snapshot(List.of(41, 42), List.of(10), true);
                TaskRepository.Snapshot unavailable = new TaskRepository.Snapshot(List.of(), List.of(), false);
                f.publishTaskObservation(null); f.publishTaskObservation(unavailable);
                check(DesktopAutomationEventJournal.observed.isEmpty(), "initial unknown refresh emitted a wake");
                f.publishTaskObservation(full);
                check(DesktopAutomationEventJournal.observed.size() == 1, "first available observation did not wake");
                f.publishTaskObservation(full);
                f.publishTaskObservation(new TaskRepository.Snapshot(List.of(41, 42), List.of(10), true));
                check(DesktopAutomationEventJournal.observed.size() == 1, "unchanged refresh emitted availability noise");
                f.publishTaskObservation(unavailable);
                check(DesktopAutomationEventJournal.observed.size() == 2, "availability loss did not wake");
                f.publishTaskObservation(unavailable); f.publishTaskObservation(null);
                check(DesktopAutomationEventJournal.observed.size() == 2, "repeated invalidation emitted a wake");
                f.publishTaskObservation(full);
                check(DesktopAutomationEventJournal.observed.size() == 3, "restoring identical snapshot did not wake");
                check(DesktopAutomationEventJournal.observed.get(0) == full
                        && DesktopAutomationEventJournal.observed.get(1) == null
                        && DesktopAutomationEventJournal.observed.get(2) == full,
                        "journal signalled before provider published availability");
                f.publishTaskObservation(new TaskRepository.Snapshot(List.of(43), List.of(11), true));
                check(DesktopAutomationEventJournal.observed.size() == 3, "task delta emitted redundant availability event");
                check(f.observedTaskSnapshot(0) == null, "journal publication widened display scope");
                """);
    }

    @Test
    public void disconnectedAndInactivePublicationsInvalidateWithoutResurrection() throws Exception {
        verify("""
                TaskRepository.Snapshot full = new TaskRepository.Snapshot(List.of(41), List.of(10), true);
                f.publishTaskObservation(full);
                f.mTaskWatcherReady = false; f.publishTaskObservation(null);
                check(DesktopAutomationEventJournal.observed.size() == 2, "disconnect did not wake");
                f.publishTaskObservation(full);
                check(DesktopAutomationEventJournal.observed.size() == 2, "disconnected publication emitted a wake");
                f.mTaskWatcherReady = true;
                check(f.observedTaskSnapshot(4) == null, "reconnect resurrected stale observation");
                f.publishTaskObservation(full);
                f.mRunning = false; f.publishTaskObservation(null);
                check(DesktopAutomationEventJournal.observed.size() == 4, "stop did not wake");
                f.publishTaskObservation(full); f.publishTaskObservation(null);
                check(DesktopAutomationEventJournal.observed.size() == 4, "inactive refresh emitted a wake");
                check(f.observedTaskSnapshot(4) == null, "inactive provider returned tasks");
                """);
    }

    @Test
    public void allLifecycleInvalidationsUseThePublicationOwner() throws Exception {
        for (final String method : new String[] {
                "start", "stop", "setTaskWatcherEnabled", "onDisconnected"}) {
            final String body = RuntimeSourceFixture.methods("DesktopTaskController", method);
            assertTrue(method + " bypasses the availability wake owner",
                    body.contains("clearDesktopOwnership()"));
            assertFalse(method + " directly accesses provider state",
                    body.contains("mObservedTaskSnapshot"));
        }
    }

    private static void verify(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class TaskRepository {
                    static java.util.function.Consumer<Snapshot> reply;
                    static int reads;
                    static void load(int display, java.util.function.Consumer<Snapshot> completion) {
                        reads++;
                        reply = completion;
                    }
                    record Snapshot(List<Integer> tasks, List<Integer> phoneTasks, boolean available) {
                        Snapshot(List<Integer> tasks, boolean available, String error) { this(tasks, List.of(), available); }
                    }
                }
                boolean mRunning = true, mTaskWatcherReady = true;
                int mDisplayId = 4;
                long mObservationGeneration;
                boolean mSnapshotInFlight, mSnapshotPending;
                boolean mDesktopOwnershipReady;
                Set<Integer> mDesktopOwnedTaskIds = Set.of();
                static class Handler { void post(Runnable r) { r.run(); } }
                final Handler mHandler = new Handler();
                void applySnapshot(TaskRepository.Snapshot s) { publishTaskObservation(s); }
                List<Integer> mLatestTasks;
                volatile TaskRepository.Snapshot mObservedTaskSnapshot;
                static Fixture current;
                static final DesktopShellActivity host = new DesktopShellActivity();
                static class DesktopShellActivity {
                    int updates;
                    TaskRepository.Snapshot raw;
                    final ShellTaskCatalog catalog = new ShellTaskCatalog((t,a) -> {});
                    int getCurrentDisplayId() { return 4; }
                    void syncTaskbarWithSnapshot(TaskRepository.Snapshot display, TaskRepository.Snapshot workspace) {
                        updates++; raw = display;
                        catalog.update(workspace.tasks.stream().map(id -> new ShellTaskCatalog.Task(id, "app" + id,
                            "title", "app", true, false, false, false)).toList(), workspace.available);
                    }
                }
                static class BuiltInWindowRegistry { static void refreshDesktopPresentations(int display) {} }
                static class Gateway {
                    DesktopShellActivity usableDesktop(int display, boolean panels) { return host; }
                    void postToHost(DesktopShellActivity h, Runnable action) { action.run(); }
                """ + RuntimeSourceFixture.methods("DesktopUiGateway", "syncTaskbarWithSnapshot") + """
                }
                static class DesktopRuntimeBridge {
                    static final Gateway UI = new Gateway();
                """ + RuntimeSourceFixture.methods("DesktopRuntimeBridge", "syncTaskbarWithSnapshot") + """
                }
                static class DesktopAutomationEventJournal {
                    static final List<TaskRepository.Snapshot> observed = new ArrayList<>();
                    static long record(String type, String operation, boolean success, String detail) {
                        observed.add(current.observedTaskSnapshot(4)); return observed.size();
                    }
                }
                public static void verify() {
                    Fixture f = new Fixture(); current = f;
                """ + scenario + "}\n" + RuntimeSourceFixture.methods("DesktopTaskController",
                "observedTaskSnapshot", "publishTaskObservation", "publishWorkspaceTasks",
                "requestSnapshot", "clearDesktopOwnership"), "ShellTaskCatalog", "ShellChangeListeners", "ResourceCleanup");
    }
}
