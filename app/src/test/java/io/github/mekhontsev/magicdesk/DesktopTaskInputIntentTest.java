package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopTaskInputIntentTest {
    @Test public void managedShortcutAndPendingIntentRequireTheSameLiveObserver() throws Exception {
        RuntimeSourceFixture.verify("""
                boolean mRunning=true, mTaskWatcherReady=true;
                int mDisplayId=4;
                static class Rect {} static class UserHandle {} static class PendingIntent {}
                static class AppLaunchTarget {}
                static class Watcher{
                    int calls;
                    int launchAppShortcut(Object... args){return ++calls;}
                    int launchPendingActivity(Object... args){return ++calls;}
                }
                final Watcher mTaskWatcher=new Watcher();
                int windowLaunchMode(int windowingMode, Rect bounds){return windowingMode;}
                int launch(boolean shortcut,int display) throws IOException {
                    return shortcut ? launchAppShortcut(display,"fixture","id",null,1,null,0,-1)
                            : launchPendingActivity(display,null,null,1,null,0,-1);
                }
                public static void verify() throws Exception {
                    for(boolean shortcut: List.of(false,true)){
                        var f=new Fixture();
                        check(f.launch(shortcut,4)==1,"live launch failed");
                        for(int n=0;n<3;n++){
                            f.mTaskWatcherReady=n!=0; f.mRunning=n!=1;
                            try { f.launch(shortcut,n==2?5:4); throw new AssertionError("launch crossed controller boundary"); }
                            catch(IOException expected){}
                        }
                        check(f.mTaskWatcher.calls==1,"inactive launch reached observer");
                    }
                }
                """ + RuntimeSourceFixture.topLevelMethods("DesktopTaskController","launchAppShortcut",
                        "launchPendingActivity","requireTaskObserver"));
    }

    @Test public void closeDoesNotFallThroughToAndroidAfterDesktopRetires() throws Exception {
        RuntimeSourceFixture.verify("""
                boolean mRunning=true,mTaskWatcherReady=true;
                int mDisplayId=4,mGeneration=1,prepared,refreshed;
                Queue mHandler=new Queue();
                static class Queue {
                    Deque<Runnable> jobs=new ArrayDeque<>();
                    boolean post(Runnable r){return jobs.add(r);}
                    void drain(){while(!jobs.isEmpty())jobs.remove().run();}
                }
                static class TaskCommandQueue {
                    static Queue worker=new Queue();
                    static void execute(Runnable r){worker.post(r);}
                }
                static class TaskRepository {
                    record ActionResult(boolean success,String message){}
                    interface ActionCallback{void onComplete(ActionResult result);}
                    static class TaskEntry {
                        int displayId=4,taskId=11; boolean fullscreen;
                        boolean isFreeform(){return !fullscreen;} boolean isFullscreen(){return fullscreen;}
                        boolean isDesktopWindow(){return !fullscreen;}
                    }
                    static int closed;
                    static ActionResult closeTaskNow(TaskEntry t){closed++;return new ActionResult(true,"");}
                }
                int prepareCloseFocus(int task){prepared++;return 11;}
                boolean closeDesktopTaskInternal(int task, TaskRepository.ActionCallback callback){return false;}
                void scheduleRefresh(int delay){refreshed++;}
                public static void verify(){
                    var f=new Fixture();var t=new TaskRepository.TaskEntry();
                    for(boolean fullscreen:List.of(false,true)) {
                        t.fullscreen=fullscreen;
                        for(boolean worker:List.of(false,true)){
                            var replies=new ArrayList<Boolean>();
                            check(f.closeTask(t,r->replies.add(r.success)), "live close rejected");
                            if(worker)f.mHandler.drain();
                            f.mGeneration+=2; f.mHandler.drain(); TaskCommandQueue.worker.drain();
                            check(TaskRepository.closed==0 && replies.equals(List.of(false)), "stale close ran or lost completion");
                        }
                    }
                    var replies=new ArrayList<Boolean>();
                    f.closeTask(t,r->replies.add(r.success)); f.mHandler.drain(); TaskCommandQueue.worker.drain();
                    check(TaskRepository.closed==1 && replies.equals(List.of(true)) && f.refreshed==0,"live close lost or UI used on worker");
                    f.mHandler.drain();check(f.refreshed==1,"missing live refresh");
                }
                """ + RuntimeSourceFixture.topLevelMethods("DesktopTaskController", "closeTask",
                        "isActiveOnDisplay","isCurrentRun","closeTaskThroughAndroid","runTaskCommand",
                        "completeActionCallback","postRunAction"));
    }

    @Test public void queuedInputCannotEnterAnotherRunOnTheSameDisplay() throws Exception {
        RuntimeSourceFixture.verify("""
                static final String TAG = "fixture";
                int mDisplayId = 7, mGeneration = 1, mObservedFocusedTaskId = 42;
                boolean mRunning = true;
                enum DesktopWindowAction { RESTORE }
                static class Log { static void w(String tag, String msg) {} }
                static class Queue {
                    final Deque<Runnable> jobs = new ArrayDeque<>();
                    boolean post(Runnable r) { return jobs.offer(r); }
                    void drain() { while (!jobs.isEmpty()) jobs.remove().run(); }
                }
                final Queue mHandler = new Queue();
                static final Queue worker = new Queue();
                static final List<String> actions = new ArrayList<>();
                void handleNativeTaskShortcut(DesktopWindowAction shortcut, int task) { actions.add("shortcut:"+task); }
                void dismissTransientActivityInternal(long generation) { actions.add("dismiss"); }
                static class TaskCommandQueue { static void execute(Runnable r) { worker.post(r); } }
                static class TaskRepository {
                    record ActionResult(boolean success,String message) {}
                    interface ActionCallback { void onComplete(ActionResult result); }
                    static ActionResult sendBackNow(int display) {
                        actions.add("back:"+display); return new ActionResult(true,"");
                    }
                }
                void input() {
                    check(handleActiveTaskShortcut(DesktopWindowAction.RESTORE), "shortcut rejected");
                    check(dismissTransientActivity(), "dismiss rejected");
                    check(sendSystemBack(), "Back rejected");
                }
                public static void verify() {
                    Fixture f = new Fixture();
                    f.input(); f.mGeneration += 2; f.mHandler.drain(); worker.drain();
                    check(actions.isEmpty(), "stale input dispatched to replacement: "+actions);
                    f.sendSystemBack(); f.mHandler.drain(); f.mGeneration += 2; worker.drain();
                    check(actions.isEmpty(), "Back escaped from the worker queue: "+actions);
                    f.input(); f.mHandler.drain(); worker.drain();
                    check(actions.containsAll(List.of("shortcut:42","dismiss","back:7")) && actions.size()==3,
                        "lost live input: "+actions);
                    f.mRunning=false;
                    check(!f.sendSystemBack() && !f.dismissTransientActivity()
                        && !f.handleActiveTaskShortcut(DesktopWindowAction.RESTORE), "accepted stopped input");
                }
                """ + RuntimeSourceFixture.topLevelMethods("DesktopTaskController", "handleActiveTaskShortcut",
                        "dismissTransientActivity", "sendSystemBack", "sendBack", "logBackFailure",
                        "isCurrentRun", "postRunAction", "runTaskCommand"));
    }

    @Test public void pendingIntentIsScopedToTheLiveCommandAndDisplay() throws Exception {
        RuntimeSourceFixture.verify("""
                boolean mRunning = true, mTaskWatcherReady = true;
                int mDisplayId = 7, mPendingWorkspaceFocusId = 42, mExpectedLaunchFocusId = 99;
                static Fixture owner;
                static class Queue { boolean running; boolean isRunning() { return running; } }
                final Queue mWorkspaceQueue = new Queue();
                static class DesktopTaskRuntime {
                    int pendingTaskFocus(int display) { return owner.pendingTaskFocus(display); }
                }
                static DesktopTaskRuntime desktopTasks(int display) {
                    return owner == null ? null : new DesktopTaskRuntime();
                }
                public static void verify() {
                    Fixture f = owner = new Fixture();
                    check(taskInputFocusTarget(7, 10) == 10, "idle tracked focus replaced observation");
                    f.mWorkspaceQueue.running = true;
                    check(taskInputFocusTarget(7, 10) == 42, "pending command lost input eligibility");
                    check(taskInputFocusTarget(8, 10) == 10, "intent escaped its display");
                    f.mWorkspaceQueue.running = false;
                    check(taskInputFocusTarget(7, 10) == 10, "completed command masked observation");
                    f.mWorkspaceQueue.running = true; f.mPendingWorkspaceFocusId = -1;
                    check(taskInputFocusTarget(7, 10) == 10, "unrelated command guessed focus");
                    f.mPendingWorkspaceFocusId = 42; f.mTaskWatcherReady = false;
                    check(taskInputFocusTarget(7, 10) == 10, "unavailable watcher retained intent");
                    f.mTaskWatcherReady = true; f.mRunning = false;
                    check(taskInputFocusTarget(7, 10) == 10, "stopped runtime retained intent");
                    owner = null;
                    check(taskInputFocusTarget(7, -1) == -1, "missing runtime invented focus");
                }
                """ + RuntimeSourceFixture.methods("DesktopTaskController", "pendingTaskFocus")
                + RuntimeSourceFixture.methods("MagicDeskRuntime", "taskInputFocusTarget"));
    }
}
