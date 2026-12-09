package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class PointerWindowCommandsTest {
    @Test public void backWaitsForTheCapturedTaskFocus() throws Exception {
        verify("""
                var task = new TaskRepository.TaskEntry(2, 17);
                backToTask(task);
                check(MagicDeskRuntime.target == 17 && TaskRepository.backDisplay == -1, "Back preceded focus");
                MagicDeskRuntime.complete(true);
                check(TaskRepository.backDisplay == 2, "Back went to another display");
                """);
    }

    @Test public void rejectedFocusNeverSendsBackToAnotherApplication() throws Exception {
        verify("""
                backToTask(new TaskRepository.TaskEntry(2, 17));
                MagicDeskRuntime.complete(false);
                check(TaskRepository.backDisplay == -1 && !mActivity.status.isEmpty(), "rejected focus still sent Back");
                """);
    }

    @Test public void losingFocusOrSessionWhileBackIsQueuedCancelsDelivery() throws Exception {
        verify("""
                for (boolean sessionChanged : List.of(false,true)) {
                    desktop.mObservedFocusedTaskId = 17;
                    backToTask(new TaskRepository.TaskEntry(2, 17));
                    MagicDeskRuntime.pending.onComplete(new TaskRepository.ActionResult(true,""));
                    if (sessionChanged) desktop.mGeneration++;
                    else desktop.mObservedFocusedTaskId = 18;
                    worker.remove().run();
                    check(TaskRepository.backDisplay == -1 && !mActivity.status.isEmpty(), "late Back was delivered");
                }
                """);
    }

    @Test public void staleDisplayTargetDoesNotSendAnyCommand() throws Exception {
        verify("""
                backToTask(new TaskRepository.TaskEntry(3, 17));
                check(MagicDeskRuntime.target == -1 && TaskRepository.backDisplay == -1, "stale display was targeted");
                """);
    }

    @Test public void arrangingUsesTheExactMenuTask() throws Exception {
        verify("""
                arrangeTask(new TaskRepository.TaskEntry(2, 17), DesktopWindowAction.SNAP_BOTTOM_LEFT);
                check(MagicDeskRuntime.target == 17 && MagicDeskRuntime.arrangement == DesktopWindowAction.SNAP_BOTTOM_LEFT, "arranged another task");
                """);
    }

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class R { static class string { static int status_switch_failed = 1; } }
                static class TaskRepository {
                    static int backDisplay = -1;
                    record ActionResult(boolean success, String message) {}
                    interface ActionCallback { void onComplete(ActionResult result); }
                    static class TaskEntry {
                        final int displayId, taskId;
                        TaskEntry(int displayId, int taskId) { this.displayId = displayId; this.taskId = taskId; }
                    }
                    static ActionResult sendBackNow(int display) {
                        backDisplay = display; return new ActionResult(true, "");
                    }
                }
                static class Activity {
                    String status = "";
                    int getCurrentDisplayId() { return 2; }
                    boolean isActivityUnavailable() { return false; }
                    void runOnUiThread(Runnable action) { action.run(); }
                    String getString(int id, String detail) { return detail; }
                    void setFailureStatus(String value) { status = value; }
                }
                static class MagicDeskRuntime {
                    static int target = -1;
                    static DesktopWindowAction arrangement;
                    static TaskRepository.ActionCallback pending;
                    static void backToTask(int display, int task, TaskRepository.ActionCallback callback) {
                        desktop.backToTask(display, task, callback);
                    }
                    static void complete(boolean success) {
                        pending.onComplete(new TaskRepository.ActionResult(success, success ? "" : "unavailable"));
                        while (!worker.isEmpty()) worker.remove().run();
                    }
                    static boolean arrangeTask(int display, int task, DesktopWindowAction action) { target = task; arrangement = action; return true; }
                }
                static Activity mActivity = new Activity();
                static Desktop desktop = new Desktop();
                static Deque<Runnable> worker = new ArrayDeque<>();
                static class TaskCommandQueue { static void execute(Runnable action) { worker.add(action); } }
                static class Desktop {
                    boolean mRunning = true, mTaskWatcherReady = true;
                    int mDisplayId = 2, mGeneration = 1, mObservedFocusedTaskId = 17;
                    void focusDesktopTask(int display, int task, TaskRepository.ActionCallback callback) {
                        MagicDeskRuntime.target=task; MagicDeskRuntime.pending=callback;
                    }
                """ + RuntimeSourceFixture.topLevelMethods("DesktopTaskController","backToTask","sendBack",
                    "isWorkspaceRequestCurrent","isCurrentRun","runTaskCommand","completeActionCallback") + """
                }
                static void clearInteractionStack() {}
                public static void verify() throws Exception { new Controller().run(); }
                static class Controller {
                void run() throws Exception {
                """ + scenario + "}\n" + RuntimeSourceFixture.methods("AppTaskController",
                        "arrangeTask", "backToTask", "reportBackResult") + "}", "DesktopWindowAction");
    }
}
