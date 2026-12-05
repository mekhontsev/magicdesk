package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/** Exercises the guard with real admission state and a deterministic migration queue. */
public final class ShellExternalTaskMigrationGuardTest {
    private static void verify(String scenario) throws Exception {
        String guard = RuntimeSourceFixture.nestedClass("ShellExternalTaskMigrationGuard",
                "ShellExternalTaskMigrationGuard").replace("final class ShellExternalTaskMigrationGuard",
                        "static final class ShellExternalTaskMigrationGuard");
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", guard + """
                record ComponentName(String getPackageName) {}
                static final ComponentName app = new ComponentName("example.app");
                record Intent(ComponentName getComponent) {
                    String getAction() { return ACTION_MAIN; }
                    Set<String> getCategories() { return Set.of(CATEGORY_LAUNCHER); }
                    int getFlags() { return 0; }
                    static final String ACTION_MAIN="main", CATEGORY_LAUNCHER="launcher";
                    static final int FLAG_ACTIVITY_CLEAR_TOP=1, FLAG_ACTIVITY_SINGLE_TOP=2,
                        FLAG_ACTIVITY_REORDER_TO_FRONT=4, FLAG_ACTIVITY_NEW_DOCUMENT=8, FLAG_ACTIVITY_MULTIPLE_TASK=16;
                }
                static final class Display { static final int DEFAULT_DISPLAY=0, INVALID_DISPLAY=-1; }
                static final class ActivityManager { static class RunningTaskInfo { int taskId=42; } }
                static final class FrameworkTaskSnapshot { static final int ACTIVITY_TYPE_STANDARD=1; }
                static final class DesktopTaskDensity { static final int INHERIT=-1; }
                static final class ShellActivityLaunchScope {
                    static boolean isActive(Intent intent,String pkg) { return false; }
                }
                interface ShellActivityStartController { interface Listener { boolean onActivityStarting(Intent i,String p); } }
                static final class Log {
                    static void i(String tag,String msg) {}
                    static void w(String tag,String msg) {}
                }
                static final class HiddenTaskApi {
                    static List<Object> getTasks(Object s,int display) throws ReflectiveOperationException {
                        return display == 7 ? List.of(app) : List.of();
                    }
                    static Object findTask(Object s,int display,int id) throws ReflectiveOperationException { finds++; return app; }
                    static int getTaskDisplayId(Object task) { return 7; }
                    static int getTaskWindowingMode(Object task) throws ReflectiveOperationException { return 5; }
                    static int getTaskActivityType(Object task) throws ReflectiveOperationException { return 1; }
                    static String getTaskPackage(Object task) { return app.getPackageName(); }
                    static int getTaskId(Object task) { return 42; }
                    static Object getTaskBaseIntent(Object task) throws ReflectiveOperationException { return new Intent(app); }
                    static ComponentName getTaskComponent(Object task) { return app; }
                }
                static final class TaskFullscreenMoveCommand {
                    static void moveTask(Object s,int id,int src,int dest,int density) throws ReflectiveOperationException {
                        check(id == 42 && src == 7 && dest == 0, "wrong move target");
                        moves++;
                    }
                }
                static final class TaskWindowingCommand {
                    static boolean normalizeFullscreenTask(Object s,int d,Object task,boolean refresh) { return true; }
                }
                static final class Executors {
                    static ExecutorService newSingleThreadExecutor(ThreadFactory factory) {
                        return new AbstractExecutorService() {
                            public void execute(Runnable r) { queue.add(r); }
                            public void shutdown() {}
                            public List<Runnable> shutdownNow() { queue.clear(); return List.of(); }
                            public boolean isShutdown() { return false; }
                            public boolean isTerminated() { return false; }
                            public boolean awaitTermination(long n,TimeUnit u) { return false; }
                        };
                    }
                }
                static final ArrayDeque<Runnable> queue=new ArrayDeque<>();
                static int finds,moves;
                public static void verify() {
                    var membership = new ShellWorkspaceMembership();
                    membership.update(Set.of(7));
                    var guard = new ShellExternalTaskMigrationGuard(new Object(), membership, id -> true, () -> false, null);
                    var intent = new Intent(app);
                """ + scenario + "\n}", "ShellWorkspaceMembership", "ExternalTaskMigrationPolicy",
                "FailureDiagnostics", "BoundedText");
    }

    @Test public void disabledAndUnrelatedDisplayEventsDoNotQueryTheFramework() throws Exception {
        verify("""
                guard.onTaskDisplayChanged(42, 7);
                check(finds == 0, "disabled guard queried framework");
                guard.configure(7, true); queue.remove().run();
                guard.onTaskDisplayChanged(42, 9);
                check(finds == 0, "unrelated display queried framework");
                guard.onTaskDisplayChanged(42, 7);
                check(finds == 1, "owned display was not captured");
                """);
    }

    @Test public void oldQueuedMoveCannotUseOrReleaseReplacementSessionsClaim() throws Exception {
        verify("""
                guard.configure(7, true); queue.remove().run();
                check(!guard.onActivityStarting(intent, "example.app"), "first launch not admitted");
                guard.configure(-1, false); guard.configure(7, true);
                check(!guard.onActivityStarting(intent, "example.app"), "replacement launch not admitted");
                queue.remove().run();
                check(moves == 0, "retired worker moved the replacement task");
                while (!queue.isEmpty()) queue.remove().run();
                check(moves == 1, "replacement session lost its move");
                """);
    }

    @Test public void phoneDesktopAppearingBeforeDispatchDoesNotStrandTheMove() throws Exception {
        verify("""
                guard.configure(7, true); queue.remove().run();
                check(!guard.onActivityStarting(intent, "example.app"), "first launch not admitted");
                membership.update(Set.of(0,7)); queue.remove().run();
                check(moves == 0, "bypassed the phone workspace");
                membership.update(Set.of(7));
                check(!guard.onActivityStarting(intent, "example.app"), "old claim blocked future migration");
                queue.remove().run();
                check(moves == 1, "resumed migration did not run");
                """);
    }
}
