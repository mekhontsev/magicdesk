package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ShellUiAutomationHandleTest {
    @Test public void dequeuedIdleReleaseCannotCloseARefreshedSession() throws Exception {
        RuntimeSourceFixture.verify("""
                static class SystemClock { static long now; static long uptimeMillis() { return now; } }
                static class Handler {
                    Runnable callback; long deadline;
                    void postAtTime(Runnable cb,long at) { callback=cb; deadline=at; }
                }
                final Handler mHandler=new Handler();
                static class Session {} final Session mSession=new Session(); final Object mOwner=new Object();
                final Runnable mIdleRelease=this::releaseIfIdle;
                long mReleaseAt; int mCalls=1, released;
                void releaseQuietly(Object owner) { check(owner==mOwner,"wrong owner"); released++; }
                public static void verify() {
                    Fixture f=new Fixture(); f.end(new Session()); check(f.mCalls==1,"retired call changed new session");
                    f.end(f.mSession);
                    Runnable old=f.mHandler.callback;
                    SystemClock.now=f.mHandler.deadline;
                    f.mCalls++; f.end(f.mSession); // Another request completed as the looper dequeued old.
                    old.run(); check(f.released==0,"old deadline closed the refreshed session");
                    SystemClock.now=f.mHandler.deadline;
                    f.mHandler.callback.run(); check(f.released==1,"lost idle release");
                }
                """ + RuntimeSourceFixture.methods("ShellUiAutomation","end","releaseIfIdle"));
    }

    @Test public void brokenDeathLinkCannotStrandTheAccessibilityConnection() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class IBinder {
                    interface DeathRecipient {}
                    void unlinkToDeath(DeathRecipient d, int flags) { throw new NoSuchElementException(); }
                }
                static class Handler { int removed; void removeCallbacks(Runnable r){ removed++; } }
                static class Session { int closed; void close(){ closed++; } }
                final Handler mHandler=new Handler(); final Runnable mIdleRelease=()->{};
                IBinder mOwner=new IBinder(); IBinder.DeathRecipient mDeath=new IBinder.DeathRecipient(){};
                int mCalls=1; Session mSession=new Session();
                public static void verify() {
                    Fixture f=new Fixture(); var owner=f.mOwner; var session=f.mSession;
                    try { f.release(owner); } catch(NoSuchElementException expected) {}
                    check(f.mOwner==null && f.mDeath==null && f.mSession==null,"old owner blocks a new client");
                    check(session.closed==1 && f.mHandler.removed==1,"framework connection leaked");
                    f.release(owner); check(session.closed==1,"double disconnect");
                }
                """ + RuntimeSourceFixture.topLevelMethods("ShellUiAutomation","release"), "ResourceCleanup");
    }

    @Test public void releaseBeforeRemoteAdmissionCannotLeaveAnOrphan() throws Exception {
        RuntimeSourceFixture.verify("""
                static class RemoteException extends Exception { }
                static class JSONException extends Exception { }
                static class JSONObject { JSONObject(String json) { } }
                static class android { static class util { static class Log {
                    static void w(String tag, String detail, Throwable error) { throw new AssertionError(error); }
                } } }
                final Object mOwner = new Object();
                final Peer mService = new Peer();
                boolean mClosed;
                int mCalls;
                static class Peer {
                    final CountDownLatch entered = new CountDownLatch(1), admit = new CountDownLatch(1);
                    int releases;
                    volatile Object live;
                    String executeUiAutomation(Object owner, String op, String args) throws RemoteException {
                        entered.countDown();
                        try { check(admit.await(5, TimeUnit.SECONDS), "command not released"); }
                        catch(InterruptedException e) { throw new AssertionError(e); }
                        live = owner;
                        return "{}";
                    }
                    synchronized void releaseUiAutomation(Object owner) throws RemoteException {
                        releases++;
                        if (owner == live) live = null;
                    }
                }
                public static void verify() throws Exception {
                    Fixture f = new Fixture();
                    var result = new FutureTask<>(() -> f.execute("ui.inspect", new JSONObject("{}")));
                    var thread = new Thread(result);
                    thread.setDaemon(true); thread.start();
                    try {
                        check(f.mService.entered.await(5, TimeUnit.SECONDS), "request did not start");
                        f.close();
                        check(f.mService.releases == 1, "release waited for command completion");
                        try { f.execute("ui.inspect", new JSONObject("{}")); throw new AssertionError("revived owner"); }
                        catch(IOException expected) { }
                    } finally { f.mService.admit.countDown(); }
                    result.get(5, TimeUnit.SECONDS);
                    f.close();
                    check(f.mService.live == null && f.mService.releases == 2, "late registration leaked");
                    Fixture idle = new Fixture();
                    idle.mService.admit.countDown();
                    idle.execute("ui.inspect", new JSONObject("{}"));
                    check(idle.mService.releases == 0, "extra IPC on ordinary path");
                    idle.close(); idle.close();
                    check(idle.mService.releases == 1 && idle.mService.live == null, "double idle release");
                }
                """ + RuntimeSourceFixture.methods("ShellUiAutomationHandle", "execute", "close", "releaseOwner"));
    }
}
