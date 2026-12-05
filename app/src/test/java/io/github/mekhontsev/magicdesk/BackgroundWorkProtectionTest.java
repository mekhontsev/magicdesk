package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import static org.junit.Assert.*;

public final class BackgroundWorkProtectionTest {
    private static final class Platform implements PlatformBackgroundWork {
        final Map<Integer, Integer> active = new HashMap<>();
        int failedUid = -1;
        int refreshed;
        @Override public Session begin(int uid) {
            if (uid == failedUid) throw new IllegalStateException("denied");
            active.merge(uid, 1, Integer::sum);
            return new Session() {
                @Override public void refresh() { refreshed++; }
                @Override public void close() { active.compute(uid, (key, count) -> count == 1 ? null : count - 1); }
            };
        }
    }

    @Test public void overlappingOwnersCannotReleaseEachOthersProtection() throws Exception {
        Platform platform = new Platform();
        var protection = new BackgroundWorkProtection<Object>(platform);
        Object desktop = new Object(), automation = new Object();
        protection.retain(desktop, Set.of(10123, 10234));
        protection.retain(automation, Set.of(10123, 10345));
        assertEquals(Integer.valueOf(1), platform.active.get(10123));
        protection.release(desktop);
        assertEquals(Set.of(10123, 10345), platform.active.keySet());
        protection.refresh();
        assertEquals(2, platform.refreshed);
        protection.release(automation);
        protection.release(automation);
        assertTrue(platform.active.isEmpty());
    }

    @Test public void hostIsProtectedWithoutHomeAndAppsAreRetainedForWorkLifetime() throws Exception {
        Platform platform = new Platform();
        var protection = new BackgroundWorkProtection<Object>(platform);
        Object work = new Object();
        protection.retain(work, Set.of(10647, 10234, 2000));
        protection.retain(work, Set.of(10345));
        protection.retain(work, Set.of());
        assertEquals(Set.of(10647, 10234, 10345), protection.uids(work));
        protection.close();
        assertTrue(platform.active.isEmpty());
        assertTrue(protection.uids(work).isEmpty());
    }

    @Test public void failedExpansionRollsBackOnlyNewResources() throws Exception {
        Platform platform = new Platform();
        var protection = new BackgroundWorkProtection<Object>(platform);
        Object work = new Object();
        protection.retain(work, Set.of(10123));
        platform.failedUid = 10345;
        assertThrows(IllegalStateException.class, () -> protection.retain(work,
                new java.util.LinkedHashSet<>(java.util.List.of(10234, 10345))));
        assertEquals(Set.of(10123), platform.active.keySet());
        assertEquals(Set.of(10123), protection.uids(work));
        protection.close();
    }

    @Test public void renewalFailureReachesOnlyOwnersOfTheFailedUid() throws Exception {
        var failure = new IllegalStateException("vendor refused UID");
        var refreshed = new java.util.ArrayList<Integer>();
        var protection = new BackgroundWorkProtection<String>(uid -> new PlatformBackgroundWork.Session() {
            @Override public void refresh() {
                refreshed.add(uid);
                if (uid == 10100) throw failure;
            }
            @Override public void close() { }
        });
        protection.retain("desktop", Set.of(10100));
        protection.retain("console", Set.of(10100, 10200));
        protection.retain("independent", Set.of(10200));
        var errors = protection.refresh();
        assertEquals(Map.of("desktop", failure, "console", failure), errors);
        assertEquals(java.util.List.of(10100, 10200), refreshed);
        errors.keySet().forEach(protection::release);
        refreshed.clear();
        assertTrue(protection.refresh().isEmpty());
        assertEquals(java.util.List.of(10200), refreshed);
        protection.close();
        assertFalse(protection.hasSessions());
    }

    @Test public void newLeasesShareThePendingRenewalAndCancelledCallbacksAreInert() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Handler {
                    java.util.List<Runnable> queued = new java.util.ArrayList<>();
                    void removeCallbacks(Runnable action) { queued.removeIf(item -> item == action); }
                    Runnable take() { check(queued.size() == 1, "not exactly one renewal"); return queued.remove(0); }
                }
                static class RuntimeDelays {
                    enum Reason { WORKING_STATE_REFRESH }
                    static void schedule(Handler handler, Runnable action, Reason reason, long interval) {
                        check(interval == 1000, "wrong renewal interval"); handler.queued.add(action);
                    }
                }
                static class Platform { long interval = 1000; long refreshIntervalMillis() { return interval; } }
                static class Protection {
                    boolean active; int refreshed;
                    boolean hasSessions() { return active; }
                    java.util.Map<String, Exception> refresh() { refreshed++; return java.util.Map.of(); }
                }
                Runnable mRefresh;
                final Platform mPlatform = new Platform(); final Handler mHandler = new Handler();
                final Protection mProtection = new Protection();
                void fail(String owner, Exception error) { throw new AssertionError(error); }
                public static void verify() {
                    Fixture f = new Fixture(); f.scheduleRefresh();
                    check(f.mHandler.queued.isEmpty(), "scheduled without protection");
                    f.mProtection.active = true; f.mPlatform.interval = 0; f.scheduleRefresh();
                    check(f.mHandler.queued.isEmpty(), "scheduled without firmware renewal");
                    f.mPlatform.interval = 1000; f.scheduleRefresh();
                    Runnable first = f.mHandler.queued.get(0);
                    f.scheduleRefresh(); f.scheduleRefresh();
                    check(f.mHandler.take() == first, "another claim replaced the first renewal");
                    first.run(); check(f.mProtection.refreshed == 1, "missed first renewal");
                    Runnable dequeued = f.mHandler.take(); f.cancelRefresh(); f.scheduleRefresh();
                    dequeued.run(); check(f.mProtection.refreshed == 1, "retired callback touched new lease");
                    f.mHandler.take().run(); check(f.mProtection.refreshed == 2, "missed new lease");
                    f.mProtection.active = false; f.mHandler.take().run();
                    check(f.mHandler.queued.isEmpty() && f.mRefresh == null, "idle timer retained");
                }
                """ + RuntimeSourceFixture.methods("ShellBackgroundWork", "refresh", "scheduleRefresh", "cancelRefresh"));
    }

    @Test public void automationCannotAcquireUnboundedWork() {
        assertThrows(IllegalArgumentException.class, () -> ShellBackgroundWork.validateDuration(0, false));
        assertThrows(IllegalArgumentException.class, () -> ShellBackgroundWork.validateDuration(1800001, false));
        ShellBackgroundWork.validateDuration(1000, false);
        ShellBackgroundWork.validateDuration(1800000, false);
        ShellBackgroundWork.validateDuration(0, true);
    }

    @Test public void cleanupErrorsDoNotRetainClaimsOrReleaseSharedOwners() throws Exception {
        var closed = new java.util.ArrayList<Integer>();
        var beginFailure = new IllegalStateException("begin");
        var closeFailure = new IllegalStateException("close");
        var protection = new BackgroundWorkProtection<Object>(uid -> {
            if (uid == 10003) throw beginFailure;
            return () -> { closed.add(uid); if (uid == 10001) throw closeFailure; };
        });
        Object work = new Object(), other = new Object();
        var pair = new java.util.LinkedHashSet<>(java.util.List.of(10001, 10002));
        protection.retain(other, Set.of(10000));
        protection.retain(work, pair);
        protection.retain(work, Set.of(10000));
        assertSame(closeFailure, assertThrows(IllegalStateException.class, () -> protection.release(work)));
        assertEquals(java.util.List.of(10001, 10002), closed);
        protection.release(work);
        closed.clear();
        pair.add(10003);
        assertSame(beginFailure, assertThrows(IllegalStateException.class, () -> protection.retain(work, pair)));
        assertArrayEquals(new Throwable[]{closeFailure}, beginFailure.getSuppressed());
        assertEquals(java.util.List.of(10001, 10002), closed);
        protection.close();
        assertEquals(java.util.List.of(10001, 10002, 10000), closed);
    }
}
