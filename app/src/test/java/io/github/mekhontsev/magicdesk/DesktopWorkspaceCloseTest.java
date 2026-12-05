package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopWorkspaceCloseTest {
    private static final String FIXTURE = """
            final Object mHostLock=new Object();
            final Map<Integer, CompletableFuture<Void>> mClosing=new HashMap<>();
            final Handler mMainHandler=new Handler();
            final Session mSession=new Session();
            static final String TAG="test";
            static class Log {static void w(String t,String msg,Throwable error){}}
            static class Display {static final int DEFAULT_DISPLAY=0;}
            static class Looper {static Object myLooper(){return null;} static Object getMainLooper(){return Fixture.class;}}
            static class Handler {
                Runnable pending; boolean accept=true;
                boolean post(Runnable r){if(accept)pending=r;return accept;}
            }
            static class DesktopDisplayTarget {
                int workspaceDisplayId=0; boolean sameBinding(DesktopDisplayTarget target){return this==target;}
            }
            static class DesktopWorkspaceRuntime {
                int displayId=0; boolean persistWorkspace=true;
                DesktopShellActivity host; DesktopShellActivity host(){return host;}
                final DesktopWorkspaceRuntime policy=this;
                final DesktopDisplayTarget target=new DesktopDisplayTarget();
                DesktopWorkspaceRuntime snapshot(){return this;}
            }
            static class DesktopShellActivity {
                boolean released,finished,broken;
                boolean changing; boolean isChangingConfigurations(){return changing;}
                int getCurrentDisplayId(){return 0;} int getTaskId(){return 1;}
                void releaseDesktopUiWindows(){released=true;if(broken)throw new IllegalStateException("UI release");}
                boolean isFinishing(){return false;}
                void finishAndRemoveTask(){finished=true;}
            }
            static class Session {
                DesktopWorkspaceRuntime current=new DesktopWorkspaceRuntime();
                DesktopShellActivity host=new DesktopShellActivity();
                DesktopWorkspaceRuntime workspace(int id){return id==0?current:null;}
                void close(int id){current=null;host=null;}
                void unregisterHost(int id,boolean changing){if(changing){current.host=null;host=null;}else close(id);}
            }
            DesktopShellActivity usableDesktopLocked(int id,boolean panels){return mSession.host;}
            static void recordSession(String type,int display,int task){}
            static class TaskCommandQueue {static Runnable pending;static void execute(Runnable r){pending=r;}}
            static class AppWindowStateStore {
                static boolean success=true; static DesktopWorkspaceRuntime saved;
                static boolean endSession(DesktopWorkspaceRuntime w){saved=w;return success;}
            }
            static class DesktopSelfTestRunState {static void noteDesktopSessionClosed(DesktopWorkspaceRuntime p,int id){}}
            static class MagicDeskRuntime {
                static Object registryLock; static Runnable released; static int cleanup;
                static void refreshDesktopTasks(){} static void scheduleLocalDesktopCleanup(){cleanup++;}
                static void preserveDesktopTasks(int id){check(!Thread.holdsLock(registryLock),"parking under registry lock");}
                static CompletableFuture<Void> observer;
                static CompletableFuture<Void> releaseDesktopWorkspace(DesktopWorkspaceRuntime w){
                    check(!Thread.holdsLock(registryLock),"release under registry lock");
                    var result=observer=new CompletableFuture<Void>();released=()->result.complete(null);return result;
                }
            }
            Fixture(){MagicDeskRuntime.registryLock=mHostLock;mSession.current.host=mSession.host;}
            """;

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", FIXTURE
                + RuntimeSourceFixture.methods("DesktopUiGateway", "clearDesktopTarget", "closeDesktopWorkspace",
                        "releaseClosedWorkspace", "flushWindowSessionState", "dispatchCloseUi", "unregister", "beginCloseLocked")
                + "public static void verify(){" + scenario + "}", "ResourceCleanup");
    }

    @Test public void rollbackDetachesOnlyMatchingBindingAndCompletesOutsideLock() throws Exception {
        verify("""
                var f=new Fixture(); var old=f.mSession.current; var host=f.mSession.host;
                f.clearDesktopTarget(null); f.clearDesktopTarget(new DesktopDisplayTarget());
                check(f.mSession.current==old && MagicDeskRuntime.released==null,"foreign rollback");
                f.clearDesktopTarget(old.target);
                check(f.mSession.current==null && TaskCommandQueue.pending==null,"not detached before release");
                var next=new DesktopWorkspaceRuntime(); var nextHost=new DesktopShellActivity();
                f.mSession.current=next; f.mSession.host=nextHost;
                MagicDeskRuntime.released.run(); TaskCommandQueue.pending.run(); f.mMainHandler.pending.run();
                check(AppWindowStateStore.saved==old && host.finished && !nextHost.finished
                        && f.mSession.current==next,"delayed teardown followed replacement");
                """);
    }

    @Test public void persistenceFailureWaitsForUiAndReportsFailure() throws Exception {
        verify("""
                var f=new Fixture();var host=f.mSession.host;
                var done=f.closeDesktopWorkspace(0); MagicDeskRuntime.released.run();
                AppWindowStateStore.success=false; TaskCommandQueue.pending.run();
                check(!done.isDone(),"close skipped outstanding UI release");
                f.mMainHandler.pending.run();
                check(done.isCompletedExceptionally() && host.finished,"failed write reported as success");
                """);
    }

    @Test public void observerFailureStillSavesAndClosesHostBeforeReporting() throws Exception {
        verify("""
                var f=new Fixture(); var old=f.mSession.current; var host=f.mSession.host;
                var done=f.closeDesktopWorkspace(0);
                var error=new IllegalStateException("observer close");
                MagicDeskRuntime.observer.completeExceptionally(error);
                f.mMainHandler.pending.run();
                check(host.finished && !done.isDone(),"observer failure skipped host or outstanding write");
                TaskCommandQueue.pending.run();
                check(AppWindowStateStore.saved==old && done.isCompletedExceptionally(),
                        "observer error erased or wrong workspace persisted");
                """);
    }

    @Test public void rejectingOrFailingUiDoesNotSkipOtherCleanup() throws Exception {
        verify("""
                var f=new Fixture(); var host=f.mSession.host; host.broken=true;
                var done=f.closeDesktopWorkspace(0); MagicDeskRuntime.released.run();
                f.mMainHandler.pending.run(); check(!done.isDone(),"write not awaited");
                TaskCommandQueue.pending.run();
                check(done.isCompletedExceptionally() && host.finished && MagicDeskRuntime.cleanup==1,
                        "sibling UI cleanup lost after failure");
                f=new Fixture(); f.mMainHandler.accept=false; done=f.closeDesktopWorkspace(0);
                MagicDeskRuntime.released.run(); TaskCommandQueue.pending.run();
                check(done.isCompletedExceptionally(),"rejected UI dispatch stranded close");
                check(f.closeDesktopWorkspace(7).isDone(),"absent workspace did not finish");
                """);
    }

    @Test public void duplicateCloseWaitsForItsOwnRetiringResidency() throws Exception {
        verify("""
                var f=new Fixture(); var first=f.closeDesktopWorkspace(0);
                check(first==f.closeDesktopWorkspace(0) && !first.isDone(),"duplicate close completed early");
                MagicDeskRuntime.released.run(); var write=TaskCommandQueue.pending; var ui=f.mMainHandler.pending;
                f.mSession.current=new DesktopWorkspaceRuntime(); f.mSession.host=new DesktopShellActivity();
                var second=f.closeDesktopWorkspace(0);
                check(first!=second,"replacement joined old close");
                write.run(); ui.run();
                check(first.isDone() && second==f.closeDesktopWorkspace(0) && !second.isDone(),
                        "old completion erased replacement close");
                MagicDeskRuntime.released.run(); TaskCommandQueue.pending.run(); f.mMainHandler.pending.run();
                check(second.isDone() && !second.isCompletedExceptionally(),"replacement did not complete");
                """);
    }

    @Test public void explicitCloseJoinsDestructionButNotConfigurationChange() throws Exception {
        verify("""
                var f=new Fixture(); var old=f.mSession.host; old.changing=true; f.unregister(old);
                check(f.mSession.current!=null && MagicDeskRuntime.released==null,"recreation retired session");
                var replacement=new DesktopShellActivity(); f.mSession.host=replacement;f.mSession.current.host=replacement;
                old.changing=false;f.unregister(old);
                check(f.mSession.current.host==replacement,"old Activity unregistered replacement");
                f.unregister(replacement);var joined=f.closeDesktopWorkspace(0);
                check(!joined.isDone(),"explicit close skipped Activity destruction");
                MagicDeskRuntime.released.run(); TaskCommandQueue.pending.run(); f.mMainHandler.pending.run();
                check(joined.isDone() && !replacement.finished,"finished the already destroyed Activity");
                """);
    }

    @Test public void transitionReportsFailedOrIncompleteCloseWithoutCancellingIt() throws Exception {
        RuntimeSourceFixture.verify("""
                static final int SESSION_CLOSE_TIMEOUT_SECONDS=0;
                static final String TAG="test";
                static class Log{static void w(String tag,String message,Throwable... failure){}}
                static Throwable reported;
                static void recordCloseFailure(String message,RuntimeException error){reported=error.getCause();}
                static class DesktopRuntimeBridge {
                    static CompletableFuture<Void> result;
                    static CompletableFuture<Void> closeDesktopWorkspace(int id){return result;}
                }
                public static void verify(){
                    var pending=DesktopRuntimeBridge.result=new CompletableFuture<>();
                    check(!closeDesktopSessionAndWait(7) && !pending.isDone(),"timeout cancelled or confirmed close");
                    Thread.currentThread().interrupt();
                    try {
                        check(!closeDesktopSessionAndWait(7) && Thread.currentThread().isInterrupted()
                                && !pending.isDone(),"interruption lost or cancelled close");
                    } finally { Thread.interrupted(); }
                    var failure=new IllegalStateException("flush");
                    pending.completeExceptionally(failure);
                    check(!closeDesktopSessionAndWait(7) && reported==failure,"lost persistence failure");
                    DesktopRuntimeBridge.result=CompletableFuture.completedFuture(null);
                    check(closeDesktopSessionAndWait(7),"successful close was rejected");
                }
                """ + RuntimeSourceFixture.methods("DesktopSessionTransitionCoordinator", "closeDesktopSessionAndWait"));
    }
}
