package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class MagicDeskExitProcessTest {
    @Test public void rejectedAndroidStopStillDeliversExitExactlyOnce() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static class MagicDeskRuntimeService {}
            static class Intent {Intent(Context c,Class<?> type){}}
            static class Context {int stops;void stopService(Intent intent){stops++;throw new SecurityException("stop");}}
            static class MagicDeskRuntimeBackend {
                Runnable pending;void prepareForStop(Runnable completion){pending=completion;completion.run();}
            }
            static MagicDeskRuntimeBackend active;
            static MagicDeskRuntimeBackend backend(){return active;}
            """ + RuntimeSourceFixture.topLevelMethods("MagicDeskRuntime","stop")
                    .replace("new AtomicBoolean()", "new java.util.concurrent.atomic.AtomicBoolean()")
                    .replace("final AtomicBoolean ", "final java.util.concurrent.atomic.AtomicBoolean ") + """
            public static void verify(){
                for(boolean hasService:List.of(false,true)){
                    var context=new Context();int[] calls={0};active=hasService?new MagicDeskRuntimeBackend():null;
                    try{stop(context,()->calls[0]++);throw new AssertionError("lost failure");}
                    catch(SecurityException expected){check("stop".equals(expected.getMessage()),"wrong failure");}
                    if(active!=null)active.pending.run();
                    check(context.stops==1 && calls[0]==1,"stop lost or repeated completion");
                }
            }
            """, "ResourceCleanup");
    }

    @Test public void exitDisablesGraphicalPresentationBeforeRemovingAnyHost() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static final List<String> events = new ArrayList<>();
            static boolean fail;
            static class Host { void showSessionStatus(String status) { } }
            static class Activity { String getString(int id) { return "exit"; } }
            static class R { static class string { static int status_exiting; } }
            static class Log { static void i(String tag, String text) { } }
            static class MagicDeskRuntime { static void clearParkedDesktopTasks() { events.add("unpark"); } }
            static class GraphicalSessions { static void prepareForExit() { events.add("stop-presentation");
                if(fail) throw new IllegalStateException("presentation"); } }
            static class BuiltInWindowRegistry {
                static void finishAll() { events.add("finish-windows"); }
            }
            static class Controller {
                boolean mOperationInProgress;
                final Host mHost = new Host();
                final Activity mActivity = new Activity();
                final String TAG = "test";
                void startExit() { events.add("cleanup"); }
                void reportExitFailure(String code, String message, Throwable e) { events.add("failure:"+e.getMessage()); }
            """ + RuntimeSourceFixture.methods("MagicDeskSessionController", "exit") + """
            }
            public static void verify() {
                for(boolean reject : List.of(false,true)) {
                    fail=reject; events.clear(); var controller = new Controller();
                    controller.exit(); controller.exit();
                    var expected = new ArrayList<>(List.of("unpark","stop-presentation","finish-windows"));
                    if(fail) expected.add("failure:presentation");
                    expected.add("cleanup");
                    check(events.equals(expected), "exit ordering: " + events);
                }
            }
            """, "ResourceCleanup");
    }

    @Test public void stopCompletesOnlyAfterSharedResourcesCloseOnce() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final List<String> events = new ArrayList<>();
                static class Resource {
                    final String name;
                    Resource(String name) { this.name = name; }
                    void stop() { events.add(name); }
                    void destroy() { events.add(name); }
                    void close() { events.add(name); }
                }
                static class Handler {
                    final List<Runnable> pending = new ArrayList<>();
                    boolean post(Runnable action) { pending.add(action); return true; }
                    void removeCallbacksAndMessages(Object token) { pending.clear(); events.add("handler"); }
                    void dispatch() { pending.remove(0).run(); }
                }
                static class MagicDeskRuntime { static void detach(Object service) { events.add("detach"); } }
                static class ShellAccess { static void removeStateListener(Object listener) { events.add("listener"); } }
                static class PhoneDisplayGuard { static void requestRestore() { events.add("phone-restore"); } }
                static class ConsoleAutoReplies { static void shutdown() { events.add("replies"); } }
                static class ConsoleTerminalRegistry { static void closeAll() { events.add("terminals"); } }
                static class GuestEnvironmentOperations { static void closeCurrent() { events.add("guest-operations"); } }
                static class GraphicalSessions { static void closeAll() { events.add("graphics"); } }
                static class AutomationCommandRuntime { static void closeCurrent() { events.add("cli"); } }
                static class RunCommandService { }
                static class Intent { Intent(Object context, Class<?> type) { check(type == RunCommandService.class, "wrong external service"); } }
                static class Service {
                    void stopService(Intent intent) { events.add("external-stop-request"); }
                    boolean mDestroyed;
                    Object mShellStateListener;
                    final Handler mHandler = new Handler();
                    Resource mDisplayCoordinator = new Resource("displays");
                    Resource mDisplayInput = new Resource("input");
                    Resource mMcpRuntime = new Resource("mcp");
                    static final String TAG="service";
                    static class Log {static void w(String tag,String message,Throwable failure){}}
                    final CompletableFuture<Void> released=new CompletableFuture<>();
                    Executor getMainExecutor(){return mHandler::post;}
                    CompletableFuture<Void> releaseTaskRuntime(Object workspace){return released;}
                    boolean failDesktop;
                    void destroyDesktopRuntime() { events.add("desktop"); if(failDesktop) throw new IllegalStateException("release"); }
                """ + RuntimeSourceFixture.methods("MagicDeskRuntimeService", "prepareForStop", "closeRuntime",
                        "releaseInputRuntime", "afterObserverRelease") + """
                }
                public static void verify() {
                    Service service = new Service();
                    service.prepareForStop(() -> events.add("complete"));
                    check(events.isEmpty(), "shutdown skipped task release acknowledgement");
                    service.released.complete(null);
                    check(events.isEmpty(), "service cleanup ran on task worker");
                    service.mHandler.dispatch();
                    var expected = List.of("detach", "listener", "phone-restore", "displays", "desktop", "input",
                            "replies", "terminals", "external-stop-request", "guest-operations", "graphics",
                            "mcp", "cli", "handler", "complete");
                    check(events.equals(expected), "shutdown order: " + events);
                    service.closeRuntime();
                    check(events.equals(expected), "onDestroy repeated completed cleanup");
                    check(service.mDestroyed && service.mDisplayInput == null && service.mMcpRuntime == null,
                            "runtime retained resources");
                    events.clear();var failing=new Service();failing.failDesktop=true;
                    failing.prepareForStop(()->events.add("complete"));failing.released.complete(null);failing.mHandler.dispatch();
                    check(events.equals(expected),"failed desktop prevented independent teardown: "+events);
                }
                """, "ResourceCleanup");
    }

    @Test public void exitAlwaysEndsProcessAfterTasksAndHomeHandoff() throws Exception {
        RuntimeSourceFixture.verify("""
                static final List<String> events = new ArrayList<>();
                static class Intent {
                    static final String ACTION_MAIN = "main", CATEGORY_HOME = "home";
                    static final int FLAG_ACTIVITY_NEW_TASK = 1;
                    Intent(String action) {}
                    Intent addCategory(String category) { return this; }
                    Intent addFlags(int flags) { return this; }
                }
                static class ActivityManager {
                    class AppTask { void finishAndRemoveTask() { events.add("task"); } }
                    List<AppTask> getAppTasks() { return List.of(new AppTask(), new AppTask()); }
                }
                static class Host {
                    boolean failHome, failTasks;
                    void startActivity(Intent intent) {
                        events.add("home");
                        if (failHome) throw new IllegalStateException();
                    }
                    ActivityManager getSystemService(Class<?> type) {
                        if (failTasks) throw new IllegalStateException();
                        return new ActivityManager();
                    }
                    void finishAndRemoveTask() { events.add("fallbackTask"); }
                    String getString(int id, String detail) { return detail; }
                }
                static class android { static class os { static class Process {
                    static int myPid() { return 123; }
                    static void killProcess(int pid) { check(pid == 123, "foreign process"); events.add("exit"); }
                } } }
                static class R { static class string { static int status_exit_failed; } }
                static class Log { static void w(String tag, String text, Throwable error) {} }
                """ + "static class AndroidAppTasks {" + RuntimeSourceFixture.methods("AndroidAppTasks", "remove") + "}" + """
                static class Controller {
                    final Host mActivity = new Host();
                    final String TAG = "test";
                    void reportExitFailure(String code, String message, Throwable error) {}
                """ + RuntimeSourceFixture.methods("MagicDeskSessionController", "openHomeAndFinishTasks") + """
                }
                public static void verify() {
                    Controller controller = new Controller();
                    controller.openHomeAndFinishTasks();
                    check(events.equals(List.of("home", "task", "task", "exit")), "Exit retained cached process or skipped cleanup");
                    events.clear();
                    controller.mActivity.failHome = controller.mActivity.failTasks = true;
                    controller.openHomeAndFinishTasks();
                    check(events.equals(List.of("home", "fallbackTask", "exit")), "failed UI cleanup cancelled Exit");
                }
                """);
    }
}
