package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;

import org.json.JSONObject;
import org.junit.Test;

/** Caller contracts for the window owner's structured return and launch acknowledgement. */
public final class RuntimeWindowHandoffRegressionTest {
    @Test
    public void taskReturnUsesTypedResultAndRestoresProtectionOnFailure() throws Exception {
        verifyReturnResult("tasks-returned=1 failed=1\n"
                + DesktopTaskReturnResult.encode(7, 1, 1), false);
        verifyReturnResult(DesktopTaskReturnResult.encode(8, 1, 0), false);
        verifyReturnResult("tasks-returned=0 failed=1", false);
        verifyReturnResult(DesktopTaskReturnResult.encode(7, 2, 0), true);
        verifyReturnResult(DesktopTaskReturnResult.encode(7, 0, 0), true);
    }

    @Test
    public void builtInLaunchCompletesOnlyAfterReadyAcknowledgement() throws Exception {
        verifyLaunch(launchFixture() + """
                public static void verify() {
                    Activity activity=new Activity();
                    launch(activity,new Intent(),new AppLaunchTarget(), DesktopRuntimeBridge.resolveToolTarget("auto", Display.id), null, error -> {
                        check(error==null, "successful acknowledgement failed"); callbacks++;
                    });
                    activity.drainUi();
                    check(callbacks==0, "built-in launch completed before readiness acknowledgement");
                    check(RecentApplications.scopes.isEmpty(), "history recorded before readiness");
                    check(DesktopRuntimeBridge.presentation.mode==DesktopLaunchMode.AUTO, "default mode forced");
                    check(DesktopRuntimeBridge.presentation.instancePolicy==DesktopTaskInstancePolicy.CREATE_NEW,
                            "default instance policy lost");
                    check(DesktopRuntimeBridge.ready.complete(new DesktopActivityLaunchResult(true,"ready")),
                            "acknowledgement already completed");
                    check(callbacks==0, "completion bypassed UI dispatch");
                    activity.drainUi();
                    check(callbacks==1, "acknowledged launch did not complete once");
                    check(RecentApplications.scopes.equals(List.of(RecentLaunchScope.DESKTOP)), "wrong managed history");
                }
                """);
    }

    @Test
    public void builtInLaunchReportsRejectedAcknowledgementAsIOException() throws Exception {
        verifyLaunch(launchFixture() + """
                public static void verify() {
                    Activity activity=new Activity();
                    List<Throwable> errors=new ArrayList<>();
                    launch(activity,new Intent(),new AppLaunchTarget(), DesktopRuntimeBridge.resolveToolTarget("auto", Display.id), null, errors::add);
                    DesktopRuntimeBridge.ready.complete(new DesktopActivityLaunchResult(false,"focus rejected"));
                    activity.drainUi();
                    check(errors.size()==1 && errors.get(0) instanceof IOException,
                            "rejected readiness did not return IOException");
                    check("focus rejected".equals(errors.get(0).getMessage()), "readiness diagnostic lost");
                    check(RecentApplications.scopes.isEmpty(), "rejected launch entered history");
                }
                """);
    }

    @Test
    public void ordinaryBuiltInLaunchDoesNotRequireShellOrDesktop() throws Exception {
        verifyLaunch(launchFixture() + """
                public static void verify() {
                    ShellAccess.ready=false;
                    MagicDeskRuntime.active=-1;
                    Display.id=0;
                    Activity activity=new Activity();
                    Intent intent=new Intent();
                    launch(activity,intent,new AppLaunchTarget(), DesktopRuntimeBridge.resolveToolTarget("auto", Display.id), null, error -> {
                        check(error==null, "shell-unavailable fallback failed"); callbacks++;
                    });
                    activity.drainUi();
                    check(callbacks==1 && activity.started==1, "fallback did not launch and complete");
                    check(intent.flags==0 && activity.startedFlags==7 && activity.startedDisplay==0,
                            "ordinary launch mutated caller Intent or changed destination");
                    check(DesktopRuntimeBridge.calls==0 && ShellAccess.calls==0, "ordinary launch used desktop/shell path");
                    ShellAccess.ready=true;
                    activity.startFailure=new IllegalStateException("activity rejected");
                    launch(activity,new Intent(),new AppLaunchTarget(), DesktopRuntimeBridge.resolveToolTarget("auto", Display.id), null, error -> {
                        check(error==activity.startFailure, "fallback failure lost"); callbacks++;
                    });
                    activity.drainUi();
                    check(callbacks==2, "fallback failure did not complete");
                    check(RecentApplications.scopes.equals(List.of(RecentLaunchScope.INDEPENDENT)),
                            "ordinary history depends on shell or recorded a failure");
                }
                """);
    }

    @Test
    public void independentPhoneToolsDoNotWaitForDesktopCommands() throws Exception {
        verifyLaunch(launchFixture() + """
                public static void verify() {
                    MagicDeskRuntime.active=7; Display.id=0;
                    TaskCommandQueue.blocked=true;
                    BuiltInDesktopAppCatalog.multiple=false;
                    Activity activity=new Activity();
                    launch(activity,new Intent(),new AppLaunchTarget(),
                            ToolLaunchTarget.resolve("phone",0,Set.of(7)),null,error -> {
                                check(error==null,"phone launch failed"); callbacks++;
                            });
                    activity.drainUi();
                    check(callbacks==1 && activity.started==1 && activity.startedDisplay==0,
                            "phone tool did not open with a stalled Desktop queue");
                    check(activity.startedFlags==5, "phone launch may reuse a managed task");
                    check(TaskCommandQueue.calls==0 && ShellAccess.calls==0 && DesktopRuntimeBridge.calls==0,
                            "independent phone tool entered Desktop/shell control");
                    check(RecentApplications.scopes.equals(List.of(RecentLaunchScope.INDEPENDENT)), "wrong launch scope");
                }
                """);
    }

    @Test
    public void ordinarySecondaryDisplayLaunchUsesShellWithoutDesktopPolicy() throws Exception {
        verifyLaunch(launchFixture() + """
                public static void verify() {
                    MagicDeskRuntime.active=-1;
                    Display.id=0;
                    Activity activity=new Activity();
                    launch(activity,new Intent(),new AppLaunchTarget(),
                            ToolLaunchTarget.resolve("display",7,Set.of()),null,error -> {
                                check(error==null,"secondary launch failed"); callbacks++;
                            });
                    activity.drainUi();
                    check(callbacks==1 && ShellAccess.calls==1 && ShellAccess.display==7,
                            "secondary display did not use exact shell placement");
                    check(activity.started==0 && DesktopRuntimeBridge.calls==0,
                            "secondary launch acquired app-side or desktop policy");
                }
                """);
    }

    @Test
    public void builtInLaunchPreservesImmediateFailuresAndClosedActivitySuppression() throws Exception {
        verifyLaunch(launchFixture() + """
                public static void verify() {
                    Activity activity=new Activity();
                    DesktopRuntimeBridge.failure=new IllegalStateException("launch rejected");
                    launch(activity,new Intent(),new AppLaunchTarget(), DesktopRuntimeBridge.resolveToolTarget("auto", Display.id), null, error -> {
                        check(error==DesktopRuntimeBridge.failure, "synchronous failure lost"); callbacks++;
                    });
                    activity.drainUi();
                    check(callbacks==1, "synchronous failure did not complete");
                    DesktopRuntimeBridge.failure=null;
                    launch(activity,new Intent(),new AppLaunchTarget(), DesktopRuntimeBridge.resolveToolTarget("auto", Display.id), null, error -> callbacks++);
                    activity.destroyed=true;
                    DesktopRuntimeBridge.ready.complete(new DesktopActivityLaunchResult(true,"ready"));
                    activity.drainUi();
                    check(callbacks==1, "destroyed activity received late completion");
                    check(RecentApplications.scopes.equals(List.of(RecentLaunchScope.DESKTOP)),
                            "successful launch lost history when caller closed");
                }
                """);
    }

    private static void verifyReturnResult(final String output, final boolean success) {
        assertEquals(success, DesktopTaskReturnResult.succeeded(output, 7));
    }

    private static void verifyLaunch(final String members) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", members, "ToolLaunchTarget", "RecentLaunchScope");
    }

    private static String launchFixture() throws Exception {
        return """
                static int callbacks;
                static class RecentApplications {
                    static final List<RecentLaunchScope> scopes = new ArrayList<>();
                    static void recordBuiltIn(Context c, Intent i, AppLaunchTarget t, RecentLaunchScope scope) { scopes.add(scope); }
                }
                interface Callback { void onComplete(Throwable error); }
                static final List<Runnable> UI=new ArrayList<>();
                static class Looper { static Looper getMainLooper() { return new Looper(); } }
                static class Handler { Handler(Looper l) {} void post(Runnable r) { UI.add(r); } }
                static class Context {
                    Object getPackageManager() { return null; }
                    void startActivity(Intent intent,Object options) {}
                }
                static class Activity extends Context {
                    int started,startedDisplay,startedFlags;
                    boolean finishing,destroyed; RuntimeException startFailure;
                    Display getDisplay() { return new Display(); }
                    void startActivity(Intent intent,Object options) {
                        if (startFailure!=null) throw startFailure;
                        started++; startedDisplay=(Integer)options; startedFlags=intent.flags;
                    }
                    void runOnUiThread(Runnable action) { UI.add(action); }
                    void drainUi() { while (!UI.isEmpty()) UI.remove(0).run(); }
                    boolean isFinishing() { return finishing; }
                    boolean isDestroyed() { return destroyed; }
                }
                static class Display { static int id=7; int getDisplayId() { return id; } }
                static class Intent {
                    static final int FLAG_ACTIVITY_NEW_TASK=1,FLAG_ACTIVITY_NEW_DOCUMENT=2,FLAG_ACTIVITY_MULTIPLE_TASK=4;
                    static final int URI_INTENT_SCHEME = 1;
                    String toUri(int mode) { return ""; }
                    int flags;
                    Intent() {} Intent(Intent source) { flags=source.flags; }
                    void addFlags(int value) { flags|=value; }
                }
                static class ActivityOptions {
                    int display;
                    static ActivityOptions makeBasic() { return new ActivityOptions(); }
                    void setLaunchDisplayId(int d) { display=d; }
                    Object toBundle() { return display; }
                }
                static class AppLaunchTarget { String packageName = "magicdesk"; }
                enum DesktopLaunchMode { AUTO, WINDOWED, FULLSCREEN }
                static class DesktopTaskInstancePolicy {
                    static final DesktopTaskInstancePolicy CREATE_NEW=new DesktopTaskInstancePolicy();
                    static final DesktopTaskInstancePolicy REUSE_EXISTING=new DesktopTaskInstancePolicy();
                    Intent applyTo(Object pm, Intent i) { return new Intent(i); }
                }
                static class DesktopLaunchPresentation {
                    DesktopLaunchMode mode = DesktopLaunchMode.AUTO;
                    static DesktopLaunchPresentation automatic() { return new DesktopLaunchPresentation(); }
                    DesktopLaunchPresentation withInstancePolicy(DesktopTaskInstancePolicy p) { instancePolicy=p; return this; }
                    Object bounds;
                    DesktopTaskInstancePolicy instancePolicy = new DesktopTaskInstancePolicy();
                }
                static class DesktopLaunchArguments { static Object empty() { return null; } }
                static class AndroidLaunchSpec {
                    enum Delivery { SHELL_INTENT }
                    static Object intent(AppLaunchTarget t, String s) { return s; }
                }
                static class DesktopLaunchRequest {
                    DesktopLaunchRequest(String n, String i, Object a, Object b, Object e,
                            DesktopLaunchPresentation p, Object args, String f) { presentation=p; }
                    DesktopLaunchPresentation presentation;
                }
                static class DesktopActivityLaunchResult {
                    interface Completion { void onComplete(DesktopActivityLaunchResult result); }
                    String error;
                    boolean success;
                    DesktopActivityLaunchResult(boolean value, String detail) { success=value; error=detail; }
                    boolean hasObservedTask() { return success; }
                }
                static class OrdinaryActivityLaunch {
                    static void requirePresentation(DesktopLaunchPresentation p) {}
                    static void launch(Context c, Intent i, AndroidLaunchSpec.Delivery delivery, int d,
                            DesktopLaunchPresentation p) {
                        ShellAccess.launchActivityOnDisplay(i, d, true);
                    }
                }
                static class InteractiveActivityLaunch {
                    static void requireDestination(Context c, int d, String unique) throws IOException {}
                    static boolean canLaunchLocally(Context c, int d, DesktopLaunchPresentation p) {
                        return c instanceof Activity a && !a.isFinishing() && !a.isDestroyed()
                                && d == 0 && Display.id == 0 && MagicDeskRuntime.active < 0;
                    }
                    static boolean canLaunchLocally(Context c, Intent i, int d, DesktopLaunchPresentation p) {
                        return canLaunchLocally(c,d,p) || c instanceof Activity a && !a.isFinishing() && !a.isDestroyed()
                                && d == 0 && Display.id == 0 && (i.flags & 5) == 5 && p.mode == DesktopLaunchMode.AUTO;
                    }
                    static void launchLocally(Context c, Intent i, int d, DesktopLaunchPresentation p) throws IOException {
                        if (!canLaunchLocally(c,i,d,p)) throw new IOException("local placement changed");
                        c.startActivity(i,Integer.valueOf(d));
                    }
                    static void launch(Context c, Intent i, AndroidLaunchSpec.Delivery delivery, int d,
                            DesktopLaunchPresentation p) throws IOException {
                        if (canLaunchLocally(c, d, p)) c.startActivity(i, Integer.valueOf(d));
                        else OrdinaryActivityLaunch.launch(c, i, delivery, d, p);
                    }
                }
                static class ShellAccess {
                    static boolean ready=true; static int calls,display;
                    static boolean isReady() { return ready; }
                    static void launchActivityOnDisplay(Intent i,int d,boolean f) {
                        check(f,"ordinary tool was not fullscreen"); calls++; display=d;
                    }
                }
                static class BuiltInDesktopAppCatalog {
                    static boolean multiple=true;
                    static boolean supportsMultipleWindows(AppLaunchTarget target) { return true; }
                    static class Entry { boolean multipleWindows=multiple; }
                    static Entry find(AppLaunchTarget target) { return new Entry(); }
                    static Object defaultWindowBounds(AppLaunchTarget target) { return null; }
                }
                static class DesktopDisplayCatalog { static void require(int display,String unique) {} }
                static class BuiltInWindowRegistry { static boolean needsSeparateTask(AppLaunchTarget t,int d) { return false; } }
                static class TaskCommandQueue {
                    static int calls; static boolean blocked;
                    static void execute(Runnable r) { calls++; if (!blocked) r.run(); }
                }
                static class TaskRepository {
                    static class TaskEntry { int taskId=41; }
                    interface ActionCallback { void onComplete(ActionResult result); }
                    static class ActionResult {
                        boolean success; String message;
                        ActionResult(boolean s,String m) { success=s; message=m; }
                    }
                    static Object loadNow(int displayId) { return new Object(); }
                }
                static class MagicDeskRuntime {
                    static int active=7;
                    static int activeDesktopDisplayId() { return active; }
                    static List<TaskRepository.TaskEntry> getVisibleFreeformTasks(int id) { return List.of(new TaskRepository.TaskEntry()); }
                }
                static class DesktopTaskController {
                    static List<TaskRepository.TaskEntry> selectVisibleFreeformTasks(Object snapshot) { return List.of(); }
                }
                static class DesktopEngine {
                    static boolean hasAny() { return MagicDeskRuntime.active >= 0; }
                }
                static class DesktopRuntimeBridge {
                    static int calls;
                    static RuntimeException failure;
                    static DesktopLaunchPresentation presentation;
                    static CompletableFuture<DesktopActivityLaunchResult> ready=new CompletableFuture<>();
                    static void launchAutomationRequest(DesktopLaunchRequest r, int d,
                            DesktopActivityLaunchResult.Completion c) {
                        calls++; presentation=r.presentation;
                        if (failure!=null) throw failure;
                        ready.thenAccept(c::onComplete);
                    }
                    static ToolLaunchTarget resolveToolTarget(String mode, int id) { return ToolLaunchTarget.resolve(mode, id, DesktopRuntimeBridge::hasWorkspace, () -> { throw new AssertionError("global lookup for explicit display"); }); }
                    static boolean hasWorkspace(int id) { return MagicDeskRuntime.active == id; }
                }
                """ + RuntimeSourceFixture.methods("BuiltInWindowLauncher", "launch", "complete");
    }
}
