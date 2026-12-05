package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class PhoneControlPanelLauncherTest {
    @Test
    public void launchCommandTargetsPhoneDisplay() {
        for (int userId : new int[]{0, 10}) {
            assertEquals("/system/bin/am start --user " + userId + " --display 0"
                            + " --activity-clear-top --activity-single-top"
                            + " -n io.github.example/.ControlActivity",
                    PhoneControlPanelLauncher.createLaunchCommand("io.github.example",
                            "io.github.example.ControlActivity", userId));
        }
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () ->
                PhoneControlPanelLauncher.createLaunchCommand("example", "example.Control", -1));
    }

    @Test
    public void commandFailureRecognizesActivityManagerErrors() {
        assertTrue(PhoneControlPanelLauncher.commandFailed(
                "Error: Activity not started"));
        assertTrue(PhoneControlPanelLauncher.commandFailed(
                "java.lang.SecurityException: Permission Denial"));
        assertFalse(PhoneControlPanelLauncher.commandFailed(
                "Starting: Intent { cmp=example/.ControlActivity }"));
    }

    @Test
    public void onlyPhoneTaskCanBeReusedAsPhonePanel() {
        assertTrue(PhoneControlPanelLauncher.isPhoneDisplay(0));
        assertFalse(PhoneControlPanelLauncher.isPhoneDisplay(3));
    }

    @Test public void unknownPlacementNeverAuthorizesRemovingAPhonePanel() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                "static class AndroidAppTasks {" + RuntimeSourceFixture.methods("AndroidAppTasks", "info", "raise", "remove") + "}"
                + RuntimeSourceFixture.methods("PhoneControlPanelLauncher", "moveExistingTaskToFront", "isPhoneDisplay") + """
            static class ControlActivity {}
            record ComponentName(Context context, Class<?> type) {}
            static class Display { static final int DEFAULT_DISPLAY=0; }
            static class HiddenTaskApi {
                static int getTaskDisplayId(ActivityManager.RecentTaskInfo info) { return info.id(); }
            }
            static final String TAG="test";
            static class Log { static void d(String tag, String message, RuntimeException error) {} }
            static class ActivityManager {
                record RecentTaskInfo(int id) {}
                static class AppTask {
                    final RecentTaskInfo info; RecentTaskInfo updated; int reads, moved, removed;
                    AppTask(int display) { info = new RecentTaskInfo(display); }
                    RecentTaskInfo getTaskInfo() { return ++reads > 1 && updated != null ? updated : info; }
                    void moveToFront() { moved++; }
                    void finishAndRemoveTask() { removed++; }
                }
                final List<AppTask> tasks = new ArrayList<>();
                List<AppTask> getAppTasks() { return tasks; }
            }
            static class Context {
                final ActivityManager manager = new ActivityManager();
                ActivityManager getSystemService(Class<?> ignored) { return manager; }
            }
            static boolean isTaskFor(ActivityManager.RecentTaskInfo info, ComponentName name) { return true; }
            public static void verify() {
                var context = new Context();
                var unknown = new ActivityManager.AppTask(-1);
                var external = new ActivityManager.AppTask(4);
                context.manager.tasks.addAll(List.of(unknown, external));
                check(!moveExistingTaskToFront(context), "wrong reuse");
                check(unknown.removed==0 && unknown.moved==0, "unobserved panel destroyed");
                check(external.removed==1, "confirmed misplaced panel not retired");
                var phone = new ActivityManager.AppTask(0);
                context.manager.tasks.add(phone);
                check(moveExistingTaskToFront(context) && phone.moved==1 && external.removed==1,
                        "available phone panel should be reused without unrelated cleanup");
                context.manager.tasks.clear();
                var returned=new ActivityManager.AppTask(7); returned.updated=new ActivityManager.RecentTaskInfo(0);
                context.manager.tasks.add(returned);
                check(moveExistingTaskToFront(context) && returned.moved==1 && returned.removed==0,
                        "removed panel which returned to the phone before cleanup");
            }
            """);
    }
}
