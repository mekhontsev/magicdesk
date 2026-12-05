package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DisplayViewerActivationTest {
    @Test public void reopenStaysIndependentOfDesktopOnTheOutput() throws Exception {
        RuntimeSourceFixture.verify("""
                static class BuiltInWindowLauncher { interface Callback { void onComplete(Throwable error); } }
                static class Session { boolean closed; final Display output = new Display(); }
                static class Display { int id = 3; int getDisplayId() { return id; } }
                static class ActivityManager {
                    static class RecentTaskInfo { int taskId; }
                    static class AppTask extends RecentTaskInfo {
                        int moves; RuntimeException raiseError;
                        AppTask(int id) { taskId=id; }
                        RecentTaskInfo getTaskInfo() { if (taskId<0) throw new IllegalArgumentException("task removed"); return this; }
                        void moveToFront() { if (raiseError!=null) throw raiseError; moves++; }
                    }
                    final List<AppTask> tasks=new ArrayList<>();
                    List<AppTask> getAppTasks() { return tasks; }
                }
                static class DesktopRuntimeBridge {
                    static boolean managed;
                    static boolean hasWorkspace(int id) { return managed; }
                }
                static class Result { boolean success = true; String message = "ok"; }
                static class MagicDeskRuntime {
                    static int focused = -1;
                    static void focusDesktopTask(int displayId, int taskId,
                            java.util.function.Consumer<Result> callback) {
                        check(displayId == 3, "wrong focus display");
                        focused = taskId; callback.accept(new Result());
                    }
                }
                final Session mSession = new Session();
                final Display display = new Display();
                final ActivityManager manager = new ActivityManager();
                boolean finishing;
                boolean isFinishing() { return finishing; }
                Display getDisplay() { return display; }
                int getTaskId() { return 7; }
                ActivityManager getSystemService(Class<?> type) { return manager; }
                public static void verify() {
                    Fixture f = new Fixture();
                    var other = new ActivityManager.AppTask(6);
                    var viewer = new ActivityManager.AppTask(7);
                    f.manager.tasks.add(new ActivityManager.AppTask(-1));
                    f.manager.tasks.add(other); f.manager.tasks.add(viewer);
                    List<Throwable> results = new ArrayList<>();
                    f.show(results::add);
                    check(viewer.moves == 1 && other.moves == 0 && results.get(0) == null,
                            "ordinary viewer did not activate its exact AppTask");
                    DesktopRuntimeBridge.managed = true;
                    f.show(results::add);
                    check(viewer.moves == 2 && MagicDeskRuntime.focused == -1 && results.get(1) == null,
                            "output Desktop took ownership of Viewer activation");
                    f.display.id = 0;
                    f.show(results::add);
                    check(results.get(2) != null && viewer.moves == 2, "migrated viewer was raised");
                    f.display.id = 3;
                    f.finishing = true;
                    f.show(results::add);
                    check(results.get(3) != null && viewer.moves == 2, "finishing viewer was raised");
                    f.finishing = false;
                    f.mSession.closed = true;
                    f.show(results::add);
                    check(results.get(4) != null && viewer.moves == 2, "detached viewer was raised");
                    f.mSession.closed = false;
                    f.manager.tasks.remove(viewer);
                    f.show(results::add);
                    check(results.size() == 6 && results.get(5) != null && other.moves == 0,
                            "missing Viewer raised another task or completed twice");
                    f.manager.tasks.add(viewer); viewer.raiseError=new IllegalArgumentException("removed after enumeration");
                    f.show(results::add);
                    check(results.get(6) instanceof IllegalStateException, "vanished target was raised");
                    viewer.raiseError=new SecurityException("not authorized");
                    f.show(results::add);
                    check(results.get(7)==viewer.raiseError, "permission failure was treated as missing");
                    viewer.raiseError=null; int[] callbacks={0};
                    try {
                        f.show(error->{ callbacks[0]++; throw new IllegalStateException("caller failed"); });
                        throw new AssertionError("caller failure silently discarded");
                    } catch (IllegalStateException expected) {
                        check(callbacks[0]==1 && "caller failed".equals(expected.getMessage()), "completion dispatched twice");
                    }
                }
                """ + "static class AndroidAppTasks {" + RuntimeSourceFixture.methods("AndroidAppTasks", "info", "find", "raise") + "}"
                + RuntimeSourceFixture.methods("DisplayViewerActivity", "show"));
    }
}
