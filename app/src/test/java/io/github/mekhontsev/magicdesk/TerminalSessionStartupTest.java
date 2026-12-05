package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class TerminalSessionStartupTest {
    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                final Object mLock=new Object();
                final CompletableFuture<Void> mInputReady=new CompletableFuture<>();
                final ByteArrayOutputStream mPendingInput=new ByteArrayOutputStream();
                static class Main { void post(Runnable r){r.run();} }
                final Main mMainHandler=new Main();
                final Listener mListener=new Listener();
                static class Listener {
                    final CountDownLatch finished=new CountDownLatch(1);
                    void onReady(){} void onFinished(){finished.countDown();}
                }
                boolean mClosed,mReady,mStarted,mStartupCommandSent;
                String mStartupCommand="read value";
                int mRows=24,mColumns=80; long mProcessId;
                PtyEndpoint mOutputEndpoint; TerminalProcessInfo mForegroundProcess;
                TerminalTransport mTransport; TerminalTransport.Factory mTransportFactory;
                IOException reported;
                void postError(IOException e){reported=e;}
                void resizeNow(int r,int c){} void writeNow(byte[] bytes){}
                void scheduleForegroundProcessRefresh(){} void queueOutput(byte[] bytes,int count){}
                static class Transport implements TerminalTransport {
                    InputStream input=InputStream.nullInputStream();
                    boolean startsCommand;
                    public long processId(){return 1;}
                    public String workingDirectory(){return "/";}
                    public InputStream inputStream(){return input;}
                    public void resize(int r,int c){} public void write(byte[] b){} public void close(){}
                    public boolean consumesStartupCommand(){return startsCommand;}
                }
                """
                + RuntimeSourceFixture.methods("ConsoleTerminalSession", "openPty", "readTransport",
                        "transportFailure", "needsStart", "rejectStart", "startFailed")
                + "public static void verify() throws Exception {var s=new Fixture();"
                + scenario + "}", "TerminalTransport", "TerminalProcessInfo", "PtyEndpoint");
    }

    @Test public void rejectedFactoryReleasesWaiterWithOriginalCause() throws Exception {
        verify("""
                var denied=new SecurityException("permission denied");
                s.mTransportFactory=(d,r,c,cmd)->{throw denied;};
                s.openPty("/",24,80);
                check(s.reported!=null && s.reported.getCause()==denied,"lost permission error");
                check(s.mInputReady.isCompletedExceptionally(),"input waiter left pending");
                check(s.mInputReady.handle((v,e)->e==s.reported).join(),"waiter received a different error");
                """);
    }

    @Test public void terminalEndingBeforeFirstOutputReleasesWaiter() throws Exception {
        verify("""
                var t=new Transport();
                var broken=new IOException("bridge disconnected");
                t.input=new InputStream(){public int read() throws IOException{throw broken;}};
                s.mReady=true;s.mTransport=t;s.readTransport(t);
                check(s.reported==broken && !s.mReady,"did not propagate read error");
                check(s.mInputReady.isCompletedExceptionally(),"read failure abandoned input waiter");
                var clean=new Fixture(); t.input=InputStream.nullInputStream();
                clean.mReady=true;clean.mTransport=t;clean.readTransport(t);
                check(!clean.mReady && clean.reported==null && clean.mInputReady.isCompletedExceptionally(),
                    "early EOF abandoned input waiter or reported a spurious read error");
                """);
    }

    @Test public void commandAlreadyLaunchedNeedsNoBannerButShellInjectionDoes() throws Exception {
        verify("""
                for (boolean launched : List.of(false,true)) {
                    var session=new Fixture();
                    var t=new Transport();t.startsCommand=launched;
                    var finish=new CountDownLatch(1);
                    t.input=new InputStream(){public int read() throws IOException {
                        try {finish.await();}catch(InterruptedException e){throw new IOException(e);}return -1;
                    }};
                    session.mTransportFactory=(d,r,c,cmd)->t;
                    try {
                        session.openPty("/",24,80);
                        check(session.mReady && session.mInputReady.isDone()==launched,
                                "input readiness depends on a banner from a running command");
                    } finally {
                        finish.countDown();
                        check(session.mListener.finished.await(5,TimeUnit.SECONDS),"PTY reader did not finish");
                    }
                }
                """);
    }

    @Test public void deniedPrerequisiteSettlesOnlyAnUnstartedSession() throws Exception {
        verify("""
                var denied=new IOException("Termux unavailable");
                check(s.needsStart(),"new session not startable");
                s.rejectStart(denied);
                check(!s.needsStart() && s.reported==denied && s.mInputReady.isCompletedExceptionally(),
                        "denial was window-only");
                var running=new Fixture();running.mStarted=true;running.mReady=true;
                running.rejectStart(denied);
                check(running.reported==null && !running.mInputReady.isDone(),"late denial poisoned running PTY");
                """);
    }
}
