package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ApplicationMenuActionsTest {
    @Test public void packageAndHostedStopsHaveDifferentOwnersAndPrerequisites() throws Exception {
        RuntimeSourceFixture.verify("""
                static class AppItem {
                    String packageName, identity;
                    AppItem(String name) { packageName=name; identity="profile:17/"+name; }
                }
                static class BuildConfig { static final String APPLICATION_ID="magicdesk"; }
                static class TaskRepository { static class TaskEntry {} interface ActionCallback {} }
                static class BuiltInWindowRegistry {
                    record ForceCloseAction() {}
                    static ForceCloseAction hosted;
                    static ForceCloseAction forceCloseAction(TaskRepository.TaskEntry t) { return t==null ? null : hosted; }
                }
                static class ShellAccess { static boolean ready; static boolean isReady() { return ready; } }
                static class MagicDeskRuntime {
                    static String packageStop; static TaskRepository.TaskEntry taskStop;
                    static void forceStopApplication(String id, TaskRepository.ActionCallback cb) { packageStop=id; }
                    static void forceStopTaskApplication(TaskRepository.TaskEntry t, TaskRepository.ActionCallback cb) { taskStop=t; }
                }
                record Stop(AppItem app, TaskRepository.TaskEntry task, BuiltInWindowRegistry.ForceCloseAction hosted) {
                """ + RuntimeSourceFixture.methods("ApplicationMenuActions", "forEntry", "enabled", "execute") + """
                }
                public static void verify() {
                    var own=new AppItem("magicdesk"); var other=new AppItem("example.app");
                    var task=new TaskRepository.TaskEntry();
                    check(Stop.forEntry(own,null)==null && Stop.forEntry(own,task)==null, "self force-stop");
                    var app=Stop.forEntry(other,null);
                    check(!app.enabled(), "package stop without shell");
                    ShellAccess.ready=true;
                    check(app.enabled(), "shell cannot stop package");
                    app.execute(null);
                    check(other.identity.equals(MagicDeskRuntime.packageStop), "lost profile identity");
                    ShellAccess.ready=false;
                    BuiltInWindowRegistry.hosted=new BuiltInWindowRegistry.ForceCloseAction();
                    var window=Stop.forEntry(own,task);
                    check(window.enabled(), "local hosted close incorrectly requires shell");
                    window.execute(null);
                    check(MagicDeskRuntime.taskStop==task && other.identity.equals(MagicDeskRuntime.packageStop),
                            "hosted close stopped package instead of the selected window");
                }
                """);
    }
}
