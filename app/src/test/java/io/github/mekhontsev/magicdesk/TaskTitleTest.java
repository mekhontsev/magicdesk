package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class TaskTitleTest {
    @Test public void snapshotsAreMaterializedOnlyForTheAttachedTerminal() throws Exception {
        RuntimeSourceFixture.verify("""
                static int dispatches;
                static <T> T callOnMain(java.util.function.Supplier<T> action) { dispatches++; return action.get(); }
                record Activity(int getTaskId, boolean isDestroyed) {}
                record Window(Activity owner) {}
                record Snapshot(int taskId) {}
                static class Entry {
                    final String id; final Window window; int reads;
                    Entry(String key, Activity a) { id = key; window = new Window(a); }
                    Snapshot snapshot(String key, Activity a, int taskId) {
                        check(id.equals(key) && a == window.owner(), "snapshotted a replacement");
                        reads++; return new Snapshot(taskId);
                    }
                }
                static Map<String,Entry> ENTRIES = new LinkedHashMap<>();
                public static void verify() {
                    ENTRIES.put("detached", new Entry("detached", null));
                    ENTRIES.put("destroyed", new Entry("destroyed", new Activity(19,true)));
                    ENTRIES.put("unrelated", new Entry("unrelated", new Activity(11,false)));
                    ENTRIES.put("wanted", new Entry("wanted", new Activity(19,false)));
                    check(snapshotForTask(-1) == null && dispatches == 0, "dispatched an unowned task");
                    check(snapshotForTask(24) == null && snapshotForTask(19).taskId() == 19, "failed to select live owner");
                    check(ENTRIES.get("wanted").reads == 1 && ENTRIES.values().stream().mapToInt(x->x.reads).sum() == 1,
                        "materialized unrelated PTY state");
                }
                """ + RuntimeSourceFixture.methods("ConsoleTerminalRegistry", "snapshotForTask"));
    }

    @Test public void localPresentationNeverLooksUpAnExternalTaskOrAnotherProfile() throws Exception {
        RuntimeSourceFixture.verify("""
                static class BuildConfig { static final String APPLICATION_ID = "md"; }
                record Labels(String title, String detail) {}
                static class Context { String getString(int id, Object... args) { return "viewer"; } }
                static class R { static class string { static int independent_viewer_source; } }
                static class AppItem { String label = "External"; }
                static class TaskRepository {
                    static class TaskEntry { String packageName = "third.party"; int userId = 0, taskId = 4; }
                }
                static class AppProfile {
                    static AppProfile current(Context ctx) { return new AppProfile(); }
                    boolean owns(int user) { return user == 0; }
                }
                static class BuiltInDesktopAppCatalog {
                    static class Entry { int fallbackLabelResId; }
                    static Entry find(TaskRepository.TaskEntry task) { return null; }
                }
                static class BuiltInWindowRegistry {
                    record Presentation(String title) {}
                    static Presentation live;
                    static int reads;
                    static Presentation presentation(TaskRepository.TaskEntry task) { reads++; return live; }
                }
                static class DesktopDisplayInfo { String name = "HDMI"; int id = 5; }
                static class DisplayPresentations {
                    static class Session { DesktopDisplayInfo source = new DesktopDisplayInfo(); }
                    static int reads; static Session viewer;
                    static Session forTask(int id) { reads++; return viewer; }
                }
                static class ConsoleTerminalRegistry {
                    static class Snapshot {
                        String workingDirectory = "/private/work";
                        String taskLabel(Context ignored) { return "My console"; }
                    }
                    static int reads;
                    static Snapshot snapshotForTask(int taskId) { reads++; return new Snapshot(); }
                }
                public static void verify() {
                    var ctx = new Context(); var task = new TaskRepository.TaskEntry(); var app = new AppItem();
                    for (String pkg : List.of("third.party", "md")) {
                        task.packageName = pkg; task.userId = pkg.equals("md") ? 1 : 0;
                        check("External".equals(resolve(ctx, app, task)), "borrowed local terminal label");
                        check(describe(ctx, app, task).equals(new Labels("External", "")), "borrowed local terminal directory");
                    }
                    check(BuiltInWindowRegistry.reads == 0 && ConsoleTerminalRegistry.reads == 0
                            && DisplayPresentations.reads == 0, "foreign task queried local registries");
                    task.userId = 0;
                    check(resolve(ctx, app, task).equals("My console"), "lost owned console title");
                    check(describe(ctx, app, task).equals(new Labels("My console", "/private/work")), "lost console details");
                    check(ConsoleTerminalRegistry.reads == 2 && DisplayPresentations.reads == 1,
                            "read terminal twice for one row or probed viewer for title only");
                    BuiltInWindowRegistry.live = new BuiltInWindowRegistry.Presentation("Hosted window");
                    DisplayPresentations.viewer = new DisplayPresentations.Session();
                    check(describe(ctx, app, task).equals(new Labels("Hosted window", "viewer")), "lost viewer source");
                    check(ConsoleTerminalRegistry.reads == 2, "known presentation and viewer queried terminal");
                }
                """ + RuntimeSourceFixture.methods("TaskTitle", "resolve", "describe", "fallback", "localWindow", "localLabels"));
    }
}
