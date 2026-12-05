package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ConsoleTerminalActionsTest {
    @Test public void absoluteSelectionsNeverQueryTheGuestWorkingDirectory() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class R { static class string { static int console_path_unknown; } }
                Fixture mActivity=this, mTerminalView=this;
                java.util.function.Supplier<Fixture> mSession=()->this;
                String text, dir="", path, error; int queries;
                String selectedText(){ return text; }
                String getString(int id){ return "unknown"; }
                void browse(Fixture session,String target){ path=target; }
                void showPathUnavailable(Throwable t){ error=t.getMessage(); }
                void withActionDirectory(Fixture session,java.util.function.Consumer<String> action){ queries++; action.accept(dir); }
                public static void verify(){
                    var f=new Fixture();
                    f.text="  '/tmp/two words' "; f.openSelectedPathOrWorkingDirectory();
                    check(f.queries==0 && "/tmp/two words".equals(f.path),"absolute path queried guest");
                    f.text="relative"; f.openSelectedPathOrWorkingDirectory();
                    check(f.queries==1 && "unknown".equals(f.error),"relative path assumed a working directory");
                    f.dir="/home/u"; f.openSelectedPathOrWorkingDirectory();
                    check(f.queries==2 && "/home/u/relative".equals(f.path),"relative path lost its directory");
                    f.dir=""; f.text=""; f.openSelectedPathOrWorkingDirectory();
                    check(f.queries==3 && "/".equals(f.path),"empty selection lost browser root fallback");
                }
                """ + RuntimeSourceFixture.methods("ConsoleTerminalActions","openSelectedPathOrWorkingDirectory"),
                "ConsolePathText","ShellFilePathPolicy","ShellCommandLine");
    }

    @Test public void lateCallbacksCannotRestartWorkAfterWindowCloses() throws Exception {
        verify("""
                Actions actions=new Actions(); int[] calls={0};
                actions.execute(() -> calls[0]++);
                actions.mContentWorker.pending.run();
                check(calls[0]==1, "active window did not execute content action");
                actions.execute(() -> calls[0]++);
                int[] cancelled={0};
                actions.pathResources.reserve().attach(()->cancelled[0]++);
                actions.close();
                check(cancelled[0]==1,"window left scoped file access running");
                actions.mContentWorker.pending.run();
                actions.execute(() -> calls[0]++);
                check(calls[0]==1 && actions.mContentWorker.submissions==2,
                        "closed window accepted or ran late work");
                check(actions.mContentWorker.stopped, "window left content worker running");
                """);
    }

    @Test public void closeRacingWithSubmissionDoesNotLeakARejectedExecution() throws Exception {
        verify("""
                Actions actions=new Actions();
                actions.mContentWorker.beforeSubmit=actions::close;
                actions.execute(() -> { throw new AssertionError("late callback ran"); });
                Actions active=new Actions(); active.mContentWorker.stopped=true;
                boolean rejected=false;
                try { active.execute(() -> {}); }
                catch (java.util.concurrent.RejectedExecutionException expected) { rejected=true; }
                check(rejected, "unrelated executor failure was swallowed");
                """);
    }

    private static void verify(String body) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class Worker {
                    Runnable pending, beforeSubmit; int submissions; boolean stopped;
                    void execute(Runnable action) {
                        if(beforeSubmit!=null) beforeSubmit.run();
                        if(stopped) throw new java.util.concurrent.RejectedExecutionException();
                        submissions++; pending=action;
                    }
                    void shutdownNow() { stopped=true; }
                }
                static class Paths {
                    Runnable cancel;
                    Paths reserve(){return this;}
                    void attach(Runnable cancel){this.cancel=cancel;}
                    void close(){if(cancel!=null)cancel.run();}
                }
                static class Actions implements AutoCloseable {
                    final Paths pathResources=new Paths();
                    final Worker mContentWorker=new Worker(); volatile boolean mClosed;
                """ + RuntimeSourceFixture.methods("ConsoleTerminalActions", "execute", "close")
                + "}\npublic static void verify() {\n" + body + "\n}");
    }
}
