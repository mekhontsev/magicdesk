package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/** Exercise the registry with controllable Binder and framework endpoints. */
public final class ShellTaskObserverManagerTest {
    @Test public void failedAdmissionCannotEvictAnActiveOwner() throws Exception {
        verify("""
                var first = new ITaskObserverCallback(); var second = new ITaskObserverCallback();
                m.start(7, first, launcher); m.start(8, second, launcher);
                rejects(() -> m.start(8, first, launcher));
                check(first.closes == 0 && second.closes == 0, "active observer evicted");
                rejects(() -> m.start(12, first, launcher));
                rejects(() -> m.start(-1, new ITaskObserverCallback(), launcher));
                check(m.requireSession(first) != null && m.requireSession(second) != null, "lost owner");
                m.close(); check(first.closes == 1 && second.closes == 1, "two-owner cleanup");
                rejects(() -> m.start(9, first, launcher));
                """);
    }

    @Test public void unlinkFailureCannotStrandObserversOrMaskStartupFailure() throws Exception {
        verify("""
                var first = new ITaskObserverCallback(); var second = new ITaskObserverCallback();
                first.failUnlink = true;
                m.start(0, first, launcher); m.start(1, second, launcher);
                m.close();
                check(first.closes == 1 && second.closes == 1, "unlink prevented framework cleanup");
                var failed = new ITaskObserverCallback(); failed.failUnlink = true;
                var original = new IllegalStateException("framework start failed");
                failed.onStart = () -> { throw original; };
                var other = new ShellTaskObserverManager();
                try { other.start(2, failed, launcher); throw new AssertionError("accepted failure"); }
                catch (IllegalStateException expected) { check(expected.getCause() == original, "masked cause"); }
                check(failed.closes == 1, "partial framework registration leaked");
                other.start(2, new ITaskObserverCallback(), launcher); other.close();
                """);
    }

    @Test public void callbackFailureRetiresImmediatelyButCannotTearDownItsOwnWorker() throws Exception {
        verify("""
                var cb = new ITaskObserverCallback(); m.start(7,cb,launcher);
                var callback = Thread.currentThread();
                var entered = new CountDownLatch(1); var finish = new CountDownLatch(1);
                var teardownThread = new java.util.concurrent.atomic.AtomicReference<Thread>();
                cb.onClose = () -> {
                    teardownThread.set(Thread.currentThread()); entered.countDown();
                    if (Thread.currentThread() != callback) {
                        try { finish.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
                    }
                };
                var pool = Executors.newSingleThreadExecutor();
                try {
                    cb.disconnect.run();
                    rejects(() -> m.requireSession(cb));
                    check(entered.await(3, TimeUnit.SECONDS), "teardown did not start");
                    check(teardownThread.get() != callback, "callback tore down its own worker");
                    rejects(() -> m.start(7, new ITaskObserverCallback(), launcher));
                    cb.death.binderDied();
                    var closing = pool.submit(m::close);
                    try { closing.get(200, TimeUnit.MILLISECONDS); throw new AssertionError("close abandoned retirement"); }
                    catch (TimeoutException expected) {}
                    finish.countDown();
                    closing.get(3, TimeUnit.SECONDS);
                    check(cb.closes == 1 && cb.unlinks == 1, "teardown repeated");
                } finally { finish.countDown(); pool.shutdownNow(); m.close(); }
                """);
    }

    @Test public void blockedStartDoesNotHoldOtherDisplaysOrPublishACancelledOwner() throws Exception {
        verify("""
                var live = new ITaskObserverCallback(); var opening = new ITaskObserverCallback();
                m.start(1, live, launcher);
                var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
                opening.onStart = () -> {
                    entered.countDown();
                    try { release.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
                };
                var pool = Executors.newFixedThreadPool(2);
                try {
                    var start = pool.submit(() -> rejects(() -> m.start(2, opening, launcher)));
                    check(entered.await(5, TimeUnit.SECONDS), "framework start not reached");
                    pool.submit(() -> {
                        check(m.requireSession(live) != null, "other display unavailable");
                        rejects(() -> m.requireSession(opening));
                        opening.death.binderDied();
                        rejects(() -> m.start(2, new ITaskObserverCallback(), launcher));
                    }).get(3, TimeUnit.SECONDS);
                    release.countDown(); start.get(5, TimeUnit.SECONDS);
                    check(opening.closes == 1 && opening.unlinks == 1, "cancelled startup leaked");
                    var replacement = new ITaskObserverCallback(); m.start(2, replacement, launcher);
                    opening.death.binderDied();
                    check(m.requireSession(replacement) != null, "stale death evicted replacement");
                } finally { release.countDown(); pool.shutdownNow(); m.close(); }
                """);
    }

    private static void verify(String body) throws Exception {
        final String owner = "ShellTaskObserverManager";
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class IBinder {
                    interface DeathRecipient { void binderDied(); }
                    DeathRecipient death;
                    boolean failUnlink;
                    int unlinks;
                    void linkToDeath(DeathRecipient recipient, int flags) throws RemoteException { death = recipient; }
                    boolean unlinkToDeath(DeathRecipient recipient, int flags) {
                        unlinks++; if (failUnlink) throw new NoSuchElementException("unlink"); return true;
                    }
                }
                static class RemoteException extends Exception {}
                static class Log { static void i(String a, String b) {} static void w(String a, String b, Throwable t) {} }
                static class ITaskObserverCallback extends IBinder {
                    IBinder asBinder() { return this; }
                    Runnable onStart = () -> {}, onClose = () -> {}, disconnect; int closes;
                }
                static class IActivityLaunchCallback {}
                static class ShellTaskObserver {
                    ITaskObserverCallback cb;
                    ShellTaskObserver(Object context, ITaskObserverCallback cb, IActivityLaunchCallback launcher,
                            ShellWorkspaceMembership membership, Runnable lost) throws ReflectiveOperationException {
                        this.cb = cb; cb.disconnect = lost;
                    }
                    void start() throws ReflectiveOperationException { cb.onStart.run(); }
                    void close() { cb.closes++; cb.onClose.run(); }
                }
                static class ShellTaskObserverManager implements Closeable {
                    final String TAG = ""; final Object mContext = null, mLock = new Object();
                    final ShellWorkspaceMembership mMembership = new ShellWorkspaceMembership();
                    final Map<IBinder, Session> mSessions = new LinkedHashMap<>();
                    boolean mClosed;
                    static String usefulMessage(Throwable t) { return t.toString(); }
                """ + RuntimeSourceFixture.topLevelMethods(owner, "start", "stop", "close", "requireSession",
                        "ownerDisconnected", "publishMembership", "retire", "release")
                + RuntimeSourceFixture.nestedClass(owner, "Session")
                + """
                }
                static void rejects(Runnable call) {
                    try { call.run(); throw new AssertionError("operation should have failed"); }
                    catch (IllegalStateException | IllegalArgumentException expected) {}
                }
                public static void verify() throws Exception {
                    var m = new ShellTaskObserverManager(); var launcher = new IActivityLaunchCallback();
                """ + body + "}", "ResourceCleanup", "ShellWorkspaceMembership");
    }
}
