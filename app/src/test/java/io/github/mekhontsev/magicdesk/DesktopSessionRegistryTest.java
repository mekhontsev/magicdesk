package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class DesktopSessionRegistryTest {
    @Test public void readinessBelongsToTheAttachedTaskAndEndsWithTheResidency() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                final int displayId = 7;
                boolean mClosed;
                record DesktopShellActivity(int getTaskId, int getCurrentDisplayId) {}
                record Snapshot(int hostTaskId) {}
                Snapshot mSnapshot = new Snapshot(41);
                java.lang.ref.WeakReference<DesktopShellActivity> mHost = new java.lang.ref.WeakReference<>(null);
                static class EventDrivenWaits {
                    enum Reason { TASK_CREATION }
                    static CountDownLatch waiting = new CountDownLatch(1);
                    static void await(Object monitor, Reason reason, long ms) throws InterruptedException {
                        waiting.countDown();
                        io.github.mekhontsev.magicdesk.EventDrivenWaits.await(monitor,
                                io.github.mekhontsev.magicdesk.EventDrivenWaits.Reason.TASK_CREATION, ms);
                    }
                }
                public static void verify() throws Exception {
                    final Fixture w = new Fixture();
                    final var old = new DesktopShellActivity(41,7);
                    final var fresh = new DesktopShellActivity(42,7);
                    w.attachHost(old);
                    check(w.awaitHostTask(-1,0) == 41, "missed early HOME attachment");
                    try { w.awaitHostTask(42,0); throw new AssertionError("wrong task satisfied launch"); }
                    catch (IOException expected) { check(expected.getMessage().contains("timed out"), "wrong cause"); }
                    final var pool = Executors.newSingleThreadExecutor();
                    try {
                        var ready = pool.submit(() -> w.awaitHostTask(42,30000));
                        check(EventDrivenWaits.waiting.await(5,TimeUnit.SECONDS), "not waiting for registration");
                        w.detachHost(); w.mSnapshot = new Snapshot(42); w.attachHost(fresh);
                        check(ready.get(5,TimeUnit.SECONDS)==42, "no attachment notification");
                        w.detachHost();
                        EventDrivenWaits.waiting = new CountDownLatch(1);
                        var lost = pool.submit(() -> w.awaitHostTask(-1,30000));
                        check(EventDrivenWaits.waiting.await(5,TimeUnit.SECONDS), "not waiting during recreation");
                        w.close();
                        try { lost.get(5,TimeUnit.SECONDS); throw new AssertionError("closed workspace became ready"); }
                        catch (ExecutionException expected) {
                            check(expected.getCause() instanceof IOException
                                    && expected.getCause().getMessage().contains("closed"), "wrong close outcome");
                        }
                    } finally { pool.shutdownNow(); }
                }
                """ + RuntimeSourceFixture.methods("DesktopWorkspaceRuntime", "attachHost", "detachHost",
                        "close", "awaitHostTask").replace("new WeakReference<>", "new java.lang.ref.WeakReference<>"),
                "EventDrivenWaits");
    }

    @Test
    public void membershipBelongsToResidencyNotItsActivity() {
        var registry = new DesktopSessionRegistry();
        assertFalse(registry.hasWorkspaces());
        var wired = DesktopDisplayTarget.wired(7);
        registry.noteTarget(wired);
        registry.noteTarget(DesktopDisplayTarget.phone());
        var captured = registry.displayIds();
        assertEquals(java.util.Set.of(0, 7), captured);
        assertTrue(registry.registerHost(7, 42, wired, DesktopSessionPolicy.USER));
        registry.unregisterHost(7, true);
        assertEquals(captured, registry.displayIds());
        registry.clearTarget(wired);
        assertEquals(java.util.Set.of(0), registry.displayIds());
        registry.close(0);
        assertFalse(registry.hasWorkspaces());
        assertTrue(registry.displayIds().isEmpty());
        assertEquals(java.util.Set.of(0, 7), captured);
    }

    @Test
    public void recreationRetainsRuntimeButCloseAndRestartDoesNot() {
        final DesktopSessionRegistry registry = new DesktopSessionRegistry();
        final DesktopDisplayTarget target = DesktopDisplayTarget.wired(7);
        registry.noteTarget(target);
        final DesktopWorkspaceRuntime first = registry.workspace(7);
        assertTrue(registry.registerHost(7, 42, target, DesktopSessionPolicy.USER));
        registry.unregisterHost(7, true);
        assertSame(first, registry.workspace(7));
        assertFalse(first.isClosed());
        assertTrue(registry.registerHost(7, 42, target, DesktopSessionPolicy.USER));
        registry.close(7);
        assertTrue(first.isClosed());
        registry.noteTarget(target);
        assertTrue(first != registry.workspace(7));
        assertFalse(registry.workspace(7).isClosed());
    }

    @Test
    public void wrongDisplayOrRepeatedUnregisterCannotCloseAnotherWorkspace() {
        final DesktopSessionRegistry registry = new DesktopSessionRegistry();
        final DesktopDisplayTarget target = DesktopDisplayTarget.wired(7);
        registry.noteTarget(target);
        final DesktopWorkspaceRuntime first = registry.workspace(7);
        assertTrue(registry.registerHost(7, 42, target, DesktopSessionPolicy.USER));
        registry.unregisterHost(0, false);
        assertSame(first, registry.workspace(7));
        assertTrue(registry.snapshot(7).hasHost());
        registry.unregisterHost(7, false);
        registry.unregisterHost(7, false);
        assertNull(registry.workspace(7));
        assertTrue(first.isClosed());
    }

    @Test
    public void admittingAnotherDisplayPreservesExistingRuntime() {
        final DesktopSessionRegistry registry = new DesktopSessionRegistry();
        registry.noteTarget(DesktopDisplayTarget.wired(7));
        final DesktopWorkspaceRuntime first = registry.workspace(7);
        registry.noteTarget(DesktopDisplayTarget.phone());
        assertFalse(first.isClosed());
        assertSame(first, registry.workspace(7));
        assertEquals(0, registry.workspace(0).displayId);
    }

    @Test
    public void registryOwnsOneAtomicSessionSnapshot() {
        final DesktopSessionRegistry registry = new DesktopSessionRegistry();
        final DesktopDisplayTarget target = DesktopDisplayTarget.wired(7);

        registry.noteTarget(target);
        assertTrue(registry.registerHost(
                7, 42, target, DesktopSessionPolicy.USER));

        final DesktopSessionSnapshot active = registry.snapshot(7);
        assertTrue(active.hasHost());
        assertSame(target, active.target());
        assertEquals(7, active.activeWorkspaceDisplayId());
        assertEquals(42, active.hostTaskId());

        registry.unregisterHost(7, false);

        final DesktopSessionSnapshot stopped = registry.snapshot(7);
        assertFalse(stopped.hasHost());
        assertNull(stopped.target());
    }

    @Test
    public void closingRegistryClearsPreparedTargetAndHostTogether() {
        final DesktopSessionRegistry registry = new DesktopSessionRegistry();
        registry.noteTarget(DesktopDisplayTarget.wireless(9));
        assertTrue(registry.registerHost(
                9, 51, DesktopDisplayTarget.wireless(9),
                DesktopSessionPolicy.USER));

        registry.close(9);

        assertFalse(registry.snapshot(9).hasHost());
        assertNull(registry.snapshot(9).target());
    }

    @Test
    public void liveHostCannotBeReplacedByAnotherTask() {
        final DesktopSessionRegistry registry = new DesktopSessionRegistry();
        registry.noteTarget(DesktopDisplayTarget.phone());
        assertTrue(registry.registerHost(
                0, 41, DesktopDisplayTarget.phone(),
                DesktopSessionPolicy.USER));

        assertFalse(registry.registerHost(
                0, 42, DesktopDisplayTarget.phone(),
                DesktopSessionPolicy.USER));

        assertEquals(0, registry.snapshot(0).activeWorkspaceDisplayId());
        assertEquals(41, registry.snapshot(0).hostTaskId());
    }

    @Test
    public void sameHostRegistrationIsIdempotent() {
        final DesktopSessionRegistry registry = new DesktopSessionRegistry();
        registry.noteTarget(DesktopDisplayTarget.phone());

        assertTrue(registry.registerHost(
                0, 41, DesktopDisplayTarget.phone(),
                DesktopSessionPolicy.USER));
        assertTrue(registry.registerHost(
                0, 41, DesktopDisplayTarget.phone(),
                DesktopSessionPolicy.USER));
        assertEquals(41, registry.snapshot(0).hostTaskId());
    }

    @Test
    public void sameTaskCannotChangeItsRegisteredTarget() {
        final DesktopSessionRegistry registry = new DesktopSessionRegistry();
        registry.noteTarget(DesktopDisplayTarget.wired(7));
        assertTrue(registry.registerHost(
                7, 41, DesktopDisplayTarget.wired(7),
                DesktopSessionPolicy.USER));

        assertFalse(registry.registerHost(
                7, 41, DesktopDisplayTarget.wireless(7),
                DesktopSessionPolicy.USER));
        assertEquals(
                DesktopDisplayOutput.Kind.WIRED,
                registry.snapshot(7).target().output.kind);
    }

    @Test
    public void hostWithoutPreparedOrResolvedTargetIsRejected() {
        final DesktopSessionRegistry registry = new DesktopSessionRegistry();

        assertFalse(registry.registerHost(
                0, 41, null, DesktopSessionPolicy.USER));
        assertFalse(registry.snapshot(0).hasHost());
    }

    @Test public void staleHostCannotChangePreparedPolicyOrJoinAnIsolatedResidency() {
        for (var policy : DesktopSessionPolicy.values()) {
            var registry = new DesktopSessionRegistry();
            var target = DesktopDisplayTarget.simulated(7);
            var different = policy == DesktopSessionPolicy.USER
                    ? DesktopSessionPolicy.ISOLATED_SELF_TEST : DesktopSessionPolicy.USER;
            registry.noteTarget(target, policy);
            var initial = registry.workspace(7);
            assertFalse(registry.registerHost(7, 41, target, different));
            assertFalse(registry.registerHost(0, 41, DesktopDisplayTarget.phone(), different));
            assertNull(registry.workspace(0));
            assertSame(initial, registry.workspace(7));
            assertFalse(registry.snapshot(7).hasHost());
            org.junit.Assert.assertThrows(IllegalStateException.class, () -> registry.noteTarget(target, different));
            assertTrue(registry.registerHost(7, 42, null, policy));
        }
    }

    @Test public void missingAndroidTaskIdentityDoesNotCreateAWorkspace() {
        var registry = new DesktopSessionRegistry();
        assertFalse(registry.registerHost(0, -1, DesktopDisplayTarget.phone(), DesktopSessionPolicy.USER));
        assertNull(registry.workspace(0));
    }

    @Test
    public void hostOnAnotherDisplayKeepsBothPreparedTargets() {
        final DesktopSessionRegistry registry = new DesktopSessionRegistry();
        registry.noteTarget(DesktopDisplayTarget.wired(7));

        assertTrue(registry.registerHost(
                0, 41, DesktopDisplayTarget.phone(),
                DesktopSessionPolicy.USER));
        assertFalse(registry.snapshot(7).hasHost());
        assertEquals(7, registry.snapshot(7).target().workspaceDisplayId);
    }
}
