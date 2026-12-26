package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class RuntimeCommandDeliveryTest {
    private static final String SERVICE = """
            static class Handler {
                final Deque<Runnable> jobs=new ArrayDeque<>();
                boolean post(Runnable r){jobs.add(r);return true;}
                void removeCallbacksAndMessages(Object token){jobs.clear();}
            }
            static class Looper {static Object getMainLooper(){return Fixture.class;} static Object myLooper(){return null;}}
            static class Input {
                int calls;
                void showKeyboard(int id,TaskRepository.ActionCallback cb){calls++;cb.onComplete(new TaskRepository.ActionResult(true,"shown"));}
                void selectDisplay(int id,TaskRepository.ActionCallback cb){calls++;cb.onComplete(new TaskRepository.ActionResult(true,"selected"));}
                void releaseForSessionClose(int id,java.util.function.Consumer<Boolean> cb){calls++;cb.accept(true);}
            }
            static class TaskRepository {record ActionResult(boolean success,String message){} interface ActionCallback{void onComplete(ActionResult r);}}
            static class Session {void prepareDisplayRemoval(int id){}}
            static class Displays{boolean hasDisplay(int id){return true;}}
            static class ShellAccess {static boolean isReady(){return true;}}
            static class DesktopOperations {static boolean isSessionTransitionInProgress(){return false;}}
            static class DesktopRuntimeBridge {static boolean hasWorkspace(int id){return true;}}
            static class CompatibilityDiagnostics {static void record(Object...args){}}
            final DisplayInputRequests mInputRequests=new DisplayInputRequests();
            Input mDisplayInput=new Input(); Session mDesktopSession=new Session();Displays mDisplayCoordinator=new Displays();
            final Handler mHandler=new Handler(); boolean mDestroyed,reject;int settings;
            final Deque<Runnable> main=new ArrayDeque<>();
            Executor getMainExecutor(){return r->{if(reject)throw new RejectedExecutionException();main.add(r);};}
            int inputDisplayId(){return 7;} void ensureInputRuntime(){}
            void refreshRuntimeSettings(Runnable cb){settings++;if(cb!=null)cb.run();}
            void drain(){while(!main.isEmpty())main.remove().run();while(!mHandler.jobs.isEmpty())mHandler.jobs.remove().run();}
            """;

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", SERVICE
                + RuntimeSourceFixture.methods("MagicDeskRuntimeService", "showInputKeyboard", "refreshSettings",
                        "releaseDisplayInput", "releaseSelectedInput", "selectInputDisplay", "postIfAlive", "postRequest")
                + "public static void verify(){"+scenario+"}", "DisplayInputRequests");
    }

    @Test public void shutdownAfterAdmissionAnswersEachRequestWithoutRunningTheAction() throws Exception {
        verify("""
                var f=new Fixture();var replies=new ArrayList<String>();
                f.refreshSettings(()->replies.add("settings"));
                f.showInputKeyboard(7,r->replies.add("keyboard:"+r.success()));
                f.selectInputDisplay(7,-1,r->replies.add("select:"+r.success()));
                f.releaseSelectedInput(7,r->replies.add("deselect:"+r.success()));
                f.releaseDisplayInput(7,ok->replies.add("release:"+ok));
                check(replies.isEmpty(),"fixture did not queue requests");
                f.mDestroyed=true;f.mHandler.removeCallbacksAndMessages(null);f.drain();
                check(replies.equals(List.of("settings","keyboard:false","select:false","deselect:true","release:false")),
                        "lost or invalid shutdown replies: "+replies);
                check(f.settings==0 && f.mDisplayInput.calls==0,"closed owner still changed settings or input");
                """);
    }

    @Test public void healthyRequestsExecuteOnceAndQueueRejectionIsTerminal() throws Exception {
        verify("""
                for(boolean reject:List.of(false,true)){
                    var f=new Fixture(); f.reject=reject;int[] settings={0};var answers=new ArrayList<Boolean>();
                    f.refreshSettings(()->settings[0]++);f.showInputKeyboard(7,r->answers.add(r.success()));
                    f.selectInputDisplay(7,-1,r->answers.add(r.success()));f.drain();
                    f.releaseSelectedInput(7,r->answers.add(r.success()));f.drain();
                    f.releaseDisplayInput(7,answers::add);f.drain();
                    check(settings[0]==1 && answers.equals(Collections.nCopies(4,!reject)),"wrong results "+answers);
                    check(f.settings==(reject?0:1) && f.mDisplayInput.calls==(reject?0:4),"unexpected side effects");
                }
                """);
    }

    @Test public void shellEventReconcilesInputOnceWithOrWithoutDesktop() throws Exception {
        RuntimeSourceFixture.verify("""
                static class android {static class os {static class Build {static class VERSION {static int SDK_INT=35;}}}}
                static class RuntimeCapabilities {static boolean allowsDesktop(int sdk){return sdk>=35;}}
                static class ShellAccess {static boolean ready;static boolean isReady(){return ready;}}
                static class ConsoleAutoReplies {static void resume(Fixture service){service.resumes++;}}
                int resumes;
                static class DesktopHomeRoleLease {static Object lease;static Object snapshot(){return lease;}}
                static class DesktopOperations {static void updateProjectionState(){}}
                static class DesktopRuntimeBridge {static void refreshDesktopControls(){} static Object workspaceDisplayIds(){return "";}}
                static class DesktopSystemTheme {static void refresh(){}}
                static class DesktopDisplayDensity {static void refresh(){}}
                static class Log {static void i(String tag,String message){}}
                static final String TAG="fixture";
                static class Input {int passes; void reconcileRuntime(){passes++;}}
                static class Platform {void startRuntime(Object runtime){} void stopRuntime(){}}
                class Session {int refreshes; void refreshOwnership(){refreshes++;handleDesktopOwnershipRefreshed(false);} void onShellReady(){}}
                boolean mDestroyed,mInitialized; Input mDisplayInput=new Input(); Session mDesktopSession=new Session();
                Platform mPlatform=new Platform();
                void startPlatformRuntime(){mPlatform.startRuntime(this);} void stopPlatformRuntime(){mPlatform.stopRuntime();}
                void initialize(){mInitialized=true; mDesktopSession.refreshOwnership();}
                void reportDesktopStartFailure(RuntimeException error){throw error;}
                boolean ownsExternalDesktop(){return false;}
                void updateNotification(){} void updateDesktopTasks(){} void updateAdaptiveBrightness(){} void updateSessionWakeLock(){}
                public static void verify(){
                    for(boolean desktop:List.of(false,true)) for(boolean ready:List.of(false,true))
                        for(boolean lease:List.of(false,true)){
                            var f=new Fixture(); f.mInitialized=desktop; ShellAccess.ready=ready; DesktopHomeRoleLease.lease=lease?f:null;
                            f.handleShellStateChanged();
                            check(f.resumes==(ready?1:0),"incorrect auto-reply resume on shell event");
                            check(f.mDisplayInput.passes==1,"input passes="+f.mDisplayInput.passes+" desktop="+desktop+" ready="+ready+" lease="+lease);
                            check(f.mDesktopSession.refreshes==(desktop||ready&&lease?1:0),"unexpected desktop access");
                        }
                    var f=new Fixture(); f.mDestroyed=true; ShellAccess.ready=true; f.handleShellStateChanged();
                    check(f.resumes==0,"destroyed service resumed auto-replies");
                    check(f.mDisplayInput.passes==0,"destroyed service touched input");
                }
                """ + RuntimeSourceFixture.methods("MagicDeskRuntimeService",
                        "handleShellStateChanged", "handleDesktopOwnershipRefreshed"));
    }
}
