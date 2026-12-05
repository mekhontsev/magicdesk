package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopTaskWatcherRetirementTest {
    private static final String FIXTURE = """
            static final String TAG="watcher";
            static class Log { static void w(String tag,String msg,Throwable error){} }
            static class TaskRepository {
                record ActionResult(boolean success,String message){}
                interface ActionCallback {void onComplete(ActionResult result);}
            }
            static class ShellTaskObserverHandle {
                int closes,commands; RuntimeException failure; boolean rejectCommand;
                void executeWorkspaceCommand(long sequence, DesktopWorkspaceCommand cmd) throws IOException {
                    commands++;if(rejectCommand)throw new IOException("rejected");
                }
                boolean configureDesktopHomeDelegate(int d,int task,IBinder token){commands++;return false;}
                void setDesktopChromeFocusable(int d,int task,boolean focus){commands++;}
                int prepareDesktopChromeHost(int d,boolean trusted){commands++;return 41;}
                void configureDesktopActivityInput(int d,IBinder token) throws IOException {commands++;}
                void close(){closes++;if(failure!=null)throw failure;}
            }
            static class DesktopWorkspaceCommand {}
            static class IBinder {}
            static class ShellAccess {static String usefulMessage(Throwable e){return e.getMessage();}}
            static class TaskCommandQueue {
                static final Worker queue=new Worker();
                static void execute(Runnable r){queue.execute(r);}
            }
            static void recordFailure(String code,String message,String detail,Throwable e){}
            long mNextWorkspaceSequence;
            static class Worker implements Executor {
                final Deque<Runnable> jobs=new ArrayDeque<>(); boolean shutdown;
                public void execute(Runnable r){
                    if(shutdown)throw new RejectedExecutionException();jobs.add(r);
                }
                void shutdown(){shutdown=true;}
                void drain(){while(!jobs.isEmpty())jobs.remove().run();}
            }
            final Worker mExecutor=new Worker();
            final LatestOperationSerializer mConfigurationOperations=new LatestOperationSerializer();
            final Map<Long,TaskRepository.ActionCallback> mWorkspaceCallbacks=new LinkedHashMap<>();
            ShellTaskObserverHandle mHandle=new ShellTaskObserverHandle();
            Object mCallback=new Object();
            long mLifecycleGeneration; boolean mDestroyed;
            CompletableFuture<Void> mDrain;
            final Deque<Runnable> main=new ArrayDeque<>();
            class Handler {void post(Runnable r){main.add(r);}}
            final Handler mHandler=new Handler();
            static class Listener {
                int generation=1,disconnects;
                int desktopRun=1;
                int currentDesktopRun(){return desktopRun;}
                boolean isActive(int value){return value==generation;}
                void onDisconnected(int value){disconnects++;}
            }
            final Listener mListener=new Listener();
            void open(int display,int generation,long lifetime){}
            """;

    @Test public void reentrantDestructionCannotRejectAnAlreadyDetachedHandle() throws Exception {
        verify("""
                var w=new Fixture(); var handle=w.mHandle;
                int[] completed={0};
                w.mWorkspaceCallbacks.put(1L,result->w.destroy());
                w.mWorkspaceCallbacks.put(2L,result->completed[0]++);
                var drain=w.stop();
                drain.thenRun(()->completed[0]++);
                check(drain==w.destroy() && !drain.isDone(),"terminal stop skipped outstanding close");
                w.mExecutor.drain();
                check(handle.closes==1 && completed[0]==2 && w.mExecutor.shutdown,
                        "reentrant shutdown lost the detached observer");
                """);
    }

    @Test public void cancellationFailureStillReleasesAllRequestsAndHandle() throws Exception {
        verify("""
                var w=new Fixture(); var handle=w.mHandle;
                var bad=new IllegalStateException("cancel");int[] delivered={0};
                w.mWorkspaceCallbacks.put(1L,result->{throw bad;});
                w.mWorkspaceCallbacks.put(2L,result->delivered[0]++);
                var drain=w.destroy();check(!drain.isDone(),"failed cancellation skipped handle release");
                w.mExecutor.drain();
                check(handle.closes==1 && delivered[0]==1 && w.mWorkspaceCallbacks.isEmpty(),
                        "listener failure skipped sibling cleanup");
                try{drain.join();throw new AssertionError("failure lost");}
                catch(CompletionException expected){check(expected.getCause()==bad,"wrong failure");}
                """);
    }

    @Test public void observerCloseFailureRemainsVisibleToConcurrentWaiters() throws Exception {
        verify("""
                var w=new Fixture();var error=w.mHandle.failure=new IllegalStateException("release");
                var disabled=w.stop();var closed=w.destroy();
                check(disabled==closed && w.mExecutor.jobs.size()==1,"repeated stop submitted more work");
                w.mExecutor.drain();
                try{closed.join();throw new AssertionError("remote failure lost");}
                catch(CompletionException expected){check(expected.getCause()==error,"wrong release failure");}
                """);
    }

    @Test public void disconnectNotifiesOnlyStillCurrentGenerationAfterCancellations() throws Exception {
        verify("""
                var w=new Fixture();
                w.mWorkspaceCallbacks.put(1L,result->{throw new IllegalStateException("listener");});
                w.postDisconnected(1);w.main.remove().run();
                check(w.mListener.disconnects==1 && w.mWorkspaceCallbacks.isEmpty(),"cleanup skipped disconnect");
                w.mWorkspaceCallbacks.put(2L,result->w.mListener.generation=2);
                w.postDisconnected(1);w.main.remove().run();
                check(w.mListener.disconnects==1,"old disconnect notified restarted listener");
                """);
    }

    @Test public void restartingCreatesAnIndependentDrainBehindPreviousWorkerOperations() throws Exception {
        verify("""
                var w=new Fixture();var old=w.mHandle;
                var first=w.stop();w.start(4,2);
                var next=w.mHandle=new ShellTaskObserverHandle();
                var second=w.destroy();
                check(first!=second && !first.isDone() && !second.isDone(),"restart reused old lifetime");
                w.mExecutor.drain();
                check(old.closes==1 && next.closes==1 && w.mExecutor.shutdown,"wrong handles released");
                first.join();second.join();
                """);
    }

    @Test public void cancelledCommandsDoNotReachShellDuringRetirement() throws Exception {
        verify("""
                var w=new Fixture();var old=w.mHandle;int[] replies={0};
                w.sendWorkspaceCommand(new DesktopWorkspaceCommand(),r->{
                    check(!r.success(),"cancelled command succeeded");replies[0]++;
                });
                w.sendWorkspaceCommand(new DesktopWorkspaceCommand(),null);
                var stopped=w.stop();
                check(replies[0]==1,"stop did not cancel the request");
                w.mExecutor.drain();stopped.join();
                check(old.commands==0 && old.closes==1 && replies[0]==1,"cancelled command reached Shell");
                """);
    }

    @Test public void chromeAndInputPreparationNeverRunAgainstARetiredObserver() throws Exception {
        verify("""
                var w=new Fixture();var old=w.mHandle;int[] rejected={0};
                TaskRepository.ActionCallback cb=r->{check(!r.success(),"stale preparation succeeded");rejected[0]++;};
                w.configureDesktopHomeDelegate(0,41,new IBinder(),cb);
                w.prepareDesktopChromeHost(4,true,cb);
                w.setDesktopChromeFocusable(4,41,true,cb);
                w.configureDesktopActivityInput(4,new IBinder());
                w.stop();w.start(8,2);w.mHandle=new ShellTaskObserverHandle();
                w.prepareDesktopChromeHost(8,false,r->check(r.success() && r.message().equals("task=41"),"new host failed"));
                TaskCommandQueue.queue.drain();check(rejected[0]==0,"worker called UI listener inline");
                while(!w.main.isEmpty())w.main.remove().run();
                check(old.commands==0 && w.mHandle.commands==1 && rejected[0]==3,"preparation crossed lifetimes");
                """);
    }

    @Test public void failedWorkspaceDispatchRepliesOnTheSameQueueAsSuccess() throws Exception {
        verify("""
                var w=new Fixture();w.mHandle.rejectCommand=true;int[] replies={0};
                w.sendWorkspaceCommand(new DesktopWorkspaceCommand(),r->{
                    check(!r.success(),"failed command succeeded");replies[0]++;
                });
                w.mExecutor.drain();
                check(replies[0]==0 && w.mWorkspaceCallbacks.isEmpty(),"worker called UI listener or leaked it");
                w.main.remove().run();
                check(replies[0]==1 && w.mHandle.commands==1,"failure result lost");
                """);
    }

    @Test public void sameObserverCannotDispatchWorkFromPreviousDesktopRun() throws Exception {
        verify("""
                var w=new Fixture();
                int[] rejected={0};
                TaskRepository.ActionCallback cb=r->{check(!r.success(),"stale command succeeded");rejected[0]++;};
                w.prepareDesktopChromeHost(4,true,cb);
                w.configureDesktopActivityInput(4,new IBinder());
                w.sendWorkspaceCommand(new DesktopWorkspaceCommand(),cb);
                w.mListener.desktopRun++;
                TaskCommandQueue.queue.drain();w.mExecutor.drain();
                while(!w.main.isEmpty())w.main.remove().run();
                check(w.mHandle.commands==0 && rejected[0]==2 && w.mWorkspaceCallbacks.isEmpty(),
                    "previous run reached unchanged observer: "+w.mHandle.commands);
                w.setDesktopChromeFocusable(4,41,true,cb);
                TaskCommandQueue.queue.drain();
                w.mListener.desktopRun++;
                while(!w.main.isEmpty())w.main.remove().run();
                check(w.mHandle.commands==1 && rejected[0]==3,"stale chrome result published to new run");
                """);
    }

    @Test public void startingAnotherObserverInvalidatesCommandsBeforeItsHandleArrives() throws Exception {
        verify("""
                var w=new Fixture(); int[] failed={0};
                TaskRepository.ActionCallback cb=r->{check(!r.success(),"stale result");failed[0]++;};
                w.prepareDesktopChromeHost(4,true,cb);
                w.configureDesktopActivityInput(4,new IBinder());
                w.sendWorkspaceCommand(new DesktopWorkspaceCommand(),cb);
                w.start(4,2);
                TaskCommandQueue.queue.drain();w.mExecutor.drain();
                while(!w.main.isEmpty())w.main.remove().run();
                check(w.mHandle.commands==0 && failed[0]==2,"old observer commands survived start");
                """);
    }

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", FIXTURE
                + RuntimeSourceFixture.nestedClass("DesktopTaskWatcher", "ChromePreparation")
                + RuntimeSourceFixture.nestedClass("DesktopTaskWatcher", "CommandTarget")
                + RuntimeSourceFixture.topLevelMethods("DesktopTaskWatcher", "start","stop","destroy","detachObserver",
                        "postDisconnected","failPendingWorkspaceCallbacks","sendWorkspaceCommand",
                        "failWorkspaceCommand","currentHandle","commandTarget","isCurrent","postCommandResult","submitChromePreparation",
                        "configureDesktopHomeDelegate","prepareDesktopChromeHost","configureDesktopActivityInput",
                        "setDesktopChromeFocusable","postMutationResult",
                        "drainPendingWorkspaceCallbacksLocked","detachHandleLocked",
                        "completeActionCallbacks","completeActionCallback")
                + "public static void verify(){" + scenario + "}", "LatestOperationSerializer", "ResourceCleanup");
    }
}
