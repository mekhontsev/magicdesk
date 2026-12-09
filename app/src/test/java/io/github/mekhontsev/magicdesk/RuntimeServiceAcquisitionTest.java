package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class RuntimeServiceAcquisitionTest {
    @Test public void sharedStartupPublishesOnlyAfterForegroundAndBothListeners() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static String reject; static Service attached; static boolean display,shell,autoStart; static int tiles;
            static void step(String name){if(name.equals(reject))throw new IllegalStateException(name);}
            static class Base {void onCreate(){}}
            static class Looper {static Object getMainLooper(){return null;}}
            static class Handler {Handler(Object l){} void removeCallbacksAndMessages(Object t){}}
            static class MagicDeskMcpRuntime {MagicDeskMcpRuntime(Service s){}}
            static class ExternalDisplayDesktopAutoStart {
                ExternalDisplayDesktopAutoStart(Service s, Handler h){autoStart=true;} void destroy(){autoStart=false;}
            }
            static class PhoneDesktopMode {static void refreshTile(Service s){tiles++;}}
            static class RuntimeDisplayCoordinator {
                interface Listener {void onDisplayStateChanged(int id, Change change);}
                enum Change {ADDED, CHANGED, REMOVED}
                RuntimeDisplayCoordinator(Service s, Handler h, Listener l){}
                void start(){step("display");display=true;} void stop(){display=false;}
            }
            static class ShellAccess {
                static void addStateListener(Object l){step("shell");shell=true;}
                static void removeStateListener(Object l){shell=false;}
            }
            static class MagicDeskRuntime {static void attach(Service s){attached=s;}}
            static class Service extends Base {
                boolean mDestroyed; Handler mHandler; MagicDeskMcpRuntime mMcpRuntime;
                RuntimeDisplayCoordinator mDisplayCoordinator; final Object mShellStateListener=new Object();
                ExternalDisplayDesktopAutoStart mDisplayAutoStart;
                final int NOTIFICATION_ID=1;
                void handleDisplayStateChanged(int id,RuntimeDisplayCoordinator.Change change){}
                void createNotificationChannel(){step("channel");} Object buildNotification(){return this;}
                void startForeground(int id,Object notification){step("foreground");}
            """ + RuntimeSourceFixture.methods("MagicDeskRuntimeService","onCreate") + """
            }
            public static void verify(){
                for(String stage:List.of("channel","foreground","display","shell")){
                    reject=stage;var service=new Service();
                    try{service.onCreate();throw new AssertionError("accepted "+stage);}
                    catch(IllegalStateException e){check(stage.equals(e.getMessage()),"lost primary");}
                    check(attached==null && !display && !shell && !autoStart && tiles==0,
                            "exposed partial service at "+stage);
                    check(service.mDestroyed,"failed creation left service live at "+stage);
                }
                reject=null;var live=new Service();live.onCreate();
                check(attached==live && !live.mDestroyed && shell && display && autoStart
                        && live.mDisplayAutoStart!=null && tiles==1,"missing shared service");
            }
            """, "ResourceCleanup");
    }

    private static final String RUNTIME = """
            boolean mInitialized,mDestroyed,mKeepDesktopAwake,mKeepScreenOn,mDisableAdaptiveBrightness;
            Object mHandler=new Object(), mInputRequests=new Object(),mConfigurationReceiver;
            int regs,unregs,closedInputs,stoppedSessions,stoppedTasks,screenReleases,brightnessCloses,platformStops;
            record Request(CompletableFuture<Void> ready){}
            final Set<Request> mPreparing=new LinkedHashSet<>();
            static final String TAG="test";
            RuntimeException failure=new IllegalStateException("injected acquisition failure");
            String failAt;boolean failUnregister,platformOwned,mPlatformRequested;
            void step(String stage){if(stage.equals(failAt))throw failure;}
            static class RuntimeCapabilities {static void requireDesktop(){}}
            static class MagicDeskSettings {
                static class Values {boolean keepDesktopAwake,keepScreenOn,disableAdaptiveBrightness;}
                static Values load(){return new Values();}
            }
            static class Log {static void w(String tag,String message,Throwable error){}}
            static class ControlActivity {static void refreshInputState(){}}
            static class MagicDeskTouchpadActivity {static void refreshInputControls(){}}
            static class DesktopOperations {static void updateProjectionState(){}}
            static class DesktopSessionWakeLock {
                Fixture owner;boolean screen;
                DesktopSessionWakeLock(Fixture f){owner=f;}
                static DesktopSessionWakeLock screen(Fixture f){var w=new DesktopSessionWakeLock(f);w.screen=true;return w;}
                void release(){if(screen)owner.screenReleases++;}
            }
            DesktopSessionWakeLock mSessionWakeLock=new DesktopSessionWakeLock(this),mScreenWakeLock;
            class DesktopAdaptiveBrightnessController {
                DesktopAdaptiveBrightnessController(Fixture f){}
                void close(){brightnessCloses++;}
            }
            DesktopAdaptiveBrightnessController mAdaptiveBrightness;
            class RuntimeDisplayInputCoordinator {
                RuntimeDisplayInputCoordinator(Fixture f,Object handler,Object requests,Runnable updated){}
                void refreshSettings(Object settings,Runnable cb){} void start(){step("input");}
                void onDesktopPrepared(Object w){} void reconcileRuntime(){} void destroy(){closedInputs++;}
            }
            RuntimeDisplayInputCoordinator mDisplayInput;
            class Display {boolean hasDisplay(int id){return true;}}
            Display mDisplayCoordinator=new Display();
            class RuntimeDesktopSessionCoordinator {
                interface Listener {void onOwnershipRefreshed(boolean changed);}
                RuntimeDesktopSessionCoordinator(Fixture f,Object handler,java.util.function.IntPredicate exists,Listener listener){}
                void start(){step("session");} void destroy(){stoppedSessions++;} void onTaskStackChanged(){}
            }
            RuntimeDesktopSessionCoordinator mDesktopSession;
            class RuntimeDesktopTaskCoordinator {
                RuntimeDesktopTaskCoordinator(Fixture f,Object h,Runnable r,java.util.function.Consumer<Object> prepared){}
                CompletableFuture<Void> destroy(){stoppedTasks++;return CompletableFuture.completedFuture(null);}
            }
            RuntimeDesktopTaskCoordinator mDesktopTaskRuntime;
            void registerConfigurationReceiver(){step("registration");mConfigurationReceiver=new Object();regs++;}
            void unregisterReceiver(Object token){unregs++;if(failUnregister)throw new IllegalStateException("cleanup failure");}
            class Platform {void startRuntime(Object context){platformOwned=true;step("platform");}
                void stopRuntime(){if(platformOwned)platformStops++;platformOwned=false;}}
            final Platform mPlatform=new Platform();
            class Mcp {void reconcile(){step("mcp");}}
            final Mcp mMcpRuntime=new Mcp();
            void updateNotification(){} void handleDesktopOwnershipRefreshed(boolean changed){}
            void updateDesktopTasks(){} void reportDesktopPrepared(){}
            """;

    @Test public void displayCallbacksEndWithTheSuccessfulRegistration() throws Exception {
        RuntimeSourceFixture.verify("""
            boolean mStarted; final Object mHandler=new Object();
            class Manager {
                boolean reject,failStop;int added,removed;
                void registerDisplayListener(Object o,Object h){if(reject)throw new IllegalStateException();added++;}
                void unregisterDisplayListener(Object o){removed++;if(failStop)throw new IllegalStateException();}
            }
            Manager mDisplayManager=new Manager();static final List<String> events=new ArrayList<>();
            enum Change {ADDED, CHANGED, REMOVED}
            java.util.function.BiConsumer<Integer,Change> publish=(id,change)->events.add("notice:"+change);
            class Listener {void onDisplayStateChanged(int id,Change change){publish.accept(id,change);}}
            final Listener mListener=new Listener();
            static void record(String event,int id){events.add(event);}
            static class SecondaryDisplayWindowing {
                static void recoverPending(){events.add("recover");} static void onDisplayRemoved(int id){events.add("remove");}
            }
            """ + RuntimeSourceFixture.methods("RuntimeDisplayCoordinator","start","stop","onDisplayChanged",
                    "onDisplayRemoved","onDisplayAdded") + """
            void dispatch(){onDisplayAdded(7);onDisplayChanged(7);onDisplayRemoved(7);}
            public static void verify(){
                var f=new Fixture();var manager=f.mDisplayManager;manager.reject=true;
                try{f.start();throw new AssertionError();}catch(IllegalStateException expected){}
                f.stop();f.dispatch();check(events.isEmpty() && manager.removed==0,"used rejected registration");
                manager.reject=false;f.start();f.start();f.dispatch();
                check(events.equals(List.of("added","recover","notice:ADDED","changed","notice:CHANGED","removed","remove","notice:REMOVED")),
                        "missing live events: "+events);
                events.clear();manager.failStop=true;try{f.stop();throw new AssertionError();}catch(IllegalStateException expected){}
                f.stop();f.dispatch();check(manager.added==1 && manager.removed==1 && events.isEmpty(),"late display callback");
            }
            """);
    }

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", RUNTIME
                + RuntimeSourceFixture.methods("MagicDeskRuntimeService","initialize","startDesktopResources",
                        "ensureInputRuntime","releaseDesktopResources","destroyDesktopRuntime","releaseInputRuntime",
                        "startPlatformRuntime","stopPlatformRuntime")
                + "public static void verify(){"+scenario+"}", "ResourceCleanup");
    }

    @Test public void failedPromotionRollsBackOnlyItsResourcesAndCanRetry() throws Exception {
        verify("""
                for(String stage:List.of("input","session","registration","platform","mcp")){
                    var f=new Fixture(); f.failAt=stage;
                    try {f.initialize();throw new AssertionError("accepted "+stage);}
                    catch(IllegalStateException expected){check(expected==f.failure,"wrong primary");}
                    check(!f.mInitialized && f.mDisplayInput==null && f.mDesktopSession==null && f.mDesktopTaskRuntime==null,
                            "published partial "+stage);
                    check(f.mAdaptiveBrightness==null && f.mScreenWakeLock==null && f.mConfigurationReceiver==null,
                            "retained acquisition "+stage);
                    check(f.closedInputs==1 && f.regs==f.unregs && !f.platformOwned, "leaked "+stage);
                    f.failAt=null;f.initialize();var session=f.mDesktopSession;f.initialize();
                    check(f.mInitialized && session!=null && session==f.mDesktopSession && f.regs==f.unregs+1,
                            "retry or idempotency failed "+stage);
                }
                """);
    }

    @Test public void independentInputSurvivesCleanupFailureAndRemainingOwnersAreReleased() throws Exception {
        verify("""
                var f=new Fixture();f.ensureInputRuntime();var input=f.mDisplayInput;
                f.failAt="platform";f.failUnregister=true;
                try {f.initialize();throw new AssertionError("accepted");}
                catch(IllegalStateException expected){
                    check(expected==f.failure && expected.getSuppressed().length==1,"lost primary or cleanup failure");
                }
                check(f.mDisplayInput==input && f.closedInputs==0,"released independent input");
                check(f.stoppedSessions==1 && f.stoppedTasks==1 && f.brightnessCloses==1 && f.screenReleases==1 && f.platformStops==1,
                        "one failed unregister stranded another owner");
                """);
    }
}
