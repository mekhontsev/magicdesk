package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The title strip carries the controls of a window that drops Android's caption. Desktop drops it
 * from every window its window commands control, the self-test's fixtures included while a
 * self-test runs, so the strip's task catalog must publish that same set of windows.
 */
public final class DesktopShellTasksTest {
    @Test
    public void publishesApplicationWindowsButNotInfrastructure() throws Exception {
        verify("""
                running = false;
                check(ids(publish(
                        task(11, "com.example", "com.example/.MainActivity", "freeform", WINDOW, false),
                        task(12, PACKAGE, PACKAGE + "/.FileManagerActivity", "freeform", WINDOW, false),
                        task(13, PACKAGE, PACKAGE + "/.DesktopActivity", "fullscreen", WORK_AREA, false),
                        home(14),
                        task(15, PACKAGE, FIXTURE, "freeform", WINDOW, false))).equals(List.of(11, 12)),
                        "outside a self-test the strip publishes applications, not infrastructure or fixtures");
                """);
    }

    @Test
    public void publishesSelfTestFixturesWhileASelfTestRuns() throws Exception {
        verify("""
                running = true;
                check(ids(publish(
                        task(11, "com.example", "com.example/.MainActivity", "freeform", WINDOW, false),
                        task(13, PACKAGE, PACKAGE + "/.DesktopActivity", "fullscreen", WORK_AREA, false),
                        task(15, PACKAGE, FIXTURE, "multi-window", WORK_AREA, false),
                        task(16, PACKAGE, FIXTURE, "freeform", WINDOW, false))).equals(List.of(11, 15, 16)),
                        "a running self-test's fixtures are windows Desktop controls");
                """);
    }

    @Test
    public void aCaptionlessFixtureCarriesItsControlsOnTheStrip() throws Exception {
        verify("""
                running = true;
                var published = publish(task(15, PACKAGE, FIXTURE, "multi-window", WORK_AREA, true));
                check(published.size() == 1, "the captionless fixture was not published");
                var window = published.get(0);
                check(window.captionless() && window.maximized() && window.active() && !window.fullscreen(),
                        "the strip cannot title a captionless fixture with its controls: " + window);
                """);
    }

    @Test
    public void aFramedWindowPublishesItsFrame() throws Exception {
        verify("""
                running = false;
                var published = publish(framed(21, 22, WINDOW, new Rect(200, 340, 1400, 1300)));
                check(published.size() == 1, "the framed window was not published");
                var window = published.get(0);
                check(window.taskId() == 21 && window.frameTaskId() == 22
                        && new WindowFrameGeometry(40, 0).equals(window.frame()),
                        "the frame cannot find its window: " + window);
                check(!window.captionless() && !window.maximized(),
                        "a framed window with a title bar has its controls in its frame: " + window);
                """);
    }

    @Test
    public void aMaximizedFramedWindowWithoutATitleBarCarriesItsControlsOnTheStrip() throws Exception {
        verify("""
                running = false;
                var window = publish(framed(21, 22, WORK_AREA, WORK_AREA)).get(0);
                check(window.captionless() && window.maximized() && WindowFrameGeometry.NONE.equals(window.frame()),
                        "the strip cannot carry the controls of a maximized framed window: " + window);
                """);
    }

    @Test
    public void theStripPublishesEveryWindowWhosePresentationDesktopChanges() throws Exception {
        final String predicate = "DesktopManagedTaskPolicy.isControllableApplicationTask(task)";
        assertTrue("presentation reconciliation no longer selects windows with " + predicate,
                RuntimeSourceFixture.methods("DesktopWindowTransitionController", "reconcilePresentation")
                        .contains(predicate));
        assertTrue("the strip's catalog must select the windows whose presentation Desktop changes",
                RuntimeSourceFixture.methods("DesktopShellTasks", "update")
                        .contains("filter(DesktopManagedTaskPolicy::isControllableApplicationTask)"));
    }

    @Test
    public void windowsPresentTheApplicationTheTaskbarShows() throws Exception {
        // MagicDesk's tools share one package; only the taskbar's lookup tells them apart.
        assertTrue("the strip and window frames must resolve a window's application as the taskbar does",
                RuntimeSourceFixture.methods("DesktopShellTasks", "application")
                        .contains("host.findOrLoadApp(host.getLauncherApps(), task)"));
        assertTrue("the taskbar no longer resolves windows with findOrLoadTask",
                RuntimeSourceFixture.methods("DesktopShellActivity", "findOrLoadApp")
                        .contains("mLauncherApps.findOrLoadTask(apps, task"));
    }

    private static void verify(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final String PACKAGE = "io.github.mekhontsev.magicdesk";
                static final String FIXTURE = PACKAGE + "/.DesktopSelfTestActivity";
                static final Rect WORK_AREA = new Rect(0, 105, 3392, 2273);
                static final Rect WINDOW = new Rect(200, 300, 1400, 1300);
                static boolean running;
                static final class Rect {
                    final int left, top, right, bottom;
                    Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                    public boolean equals(Object other) {
                        return other instanceof Rect o && o.left == left && o.top == top
                                && o.right == right && o.bottom == bottom;
                    }
                    public int hashCode() { return Objects.hash(left, top, right, bottom); }
                }
                static final class TaskRepository {
                    static final String MULTI_WINDOW_MODE = "multi-window";
                    static final class Snapshot {
                        final boolean available; final List<TaskEntry> tasks;
                        Snapshot(boolean available, List<TaskEntry> tasks) {
                            this.available = available; this.tasks = tasks;
                        }
                    }
                    static final class TaskEntry {
                        final int rootTaskId, taskId, userId = 0, displayId = 0, frameTaskId;
                        final String packageName, componentName, windowingMode;
                        final Rect bounds, contentBounds; final boolean home, active;
                        TaskEntry(int root, int task, String pkg, String component, String mode, Rect bounds,
                                boolean home, boolean active) {
                            this(root, task, pkg, component, mode, bounds, home, active, -1, bounds);
                        }
                        TaskEntry(int root, int task, String pkg, String component, String mode, Rect bounds,
                                boolean home, boolean active, int frameTaskId, Rect contentBounds) {
                            rootTaskId = root; taskId = task; packageName = pkg; componentName = component;
                            windowingMode = mode; this.bounds = bounds; this.home = home; this.active = active;
                            this.frameTaskId = frameTaskId; this.contentBounds = contentBounds;
                        }
                """ + RuntimeSourceFixture.methods("TaskRepository", "isFreeform", "isFullscreen",
                        "isCaptionlessWindow", "isFramedWindow", "frameGeometry", "isDesktopWindow", "hasBounds") + """
                    }
                }
                static final class DesktopManagedTaskPolicy {
                    static final String MAGICDESK_PACKAGE = PACKAGE;
                """ + RuntimeSourceFixture.methods("DesktopManagedTaskPolicy",
                        "isManagedApplicationTask", "isControllableApplicationTask") + """
                }
                static final class PackageNameValidator {
                    static boolean isSafe(String name) { return name != null && !name.isEmpty(); }
                }
                static final class BuiltInDesktopAppCatalog {
                    static boolean isManagedTask(TaskRepository.TaskEntry task) {
                        return task.componentName.endsWith(".FileManagerActivity");
                    }
                }
                static final class DesktopSelfTestController { static boolean isRunning() { return running; } }
                static final class DesktopSelfTestComponents {
                    static boolean isFixtureTask(TaskRepository.TaskEntry task) {
                        return task != null && FIXTURE.equals(task.componentName);
                    }
                }
                static final class AppItem { }
                static final class LauncherAppRepository {
                    static AppItem findApplication(Object launcherApps, Object application) { return null; }
                }
                static final class TaskTitle {
                    static String resolve(Host host, AppItem app, TaskRepository.TaskEntry task) {
                        return task.componentName;
                    }
                }
                static final class BoundedText {
                    static String prefix(String value, int size) {
                        return value.length() <= size ? value : value.substring(0, size);
                    }
                }
                static final class MagicDeskRuntime {
                    static boolean isTaskConcealed(int displayId, int taskId) { return false; }
                }
                record Area(int left, int top, int right, int bottom) { }
                record Layout(Area workArea) { }
                static final class Host {
                    Object getLauncherApps() { return null; }
                    Host appProfile() { return this; }
                    Object application(TaskRepository.TaskEntry task) { return task.packageName; }
                    int getCurrentDisplayId() { return 0; }
                    Host panels() { return this; }
                    Host shellScope() { return this; }
                    Layout snapshot() {
                        return new Layout(new Area(WORK_AREA.left, WORK_AREA.top, WORK_AREA.right, WORK_AREA.bottom));
                    }
                }
                final Host host = new Host();
                final ShellTaskCatalog catalog = new ShellTaskCatalog((task, action) -> { });
                TaskRepository.Snapshot tasks;
                static TaskRepository.TaskEntry task(int id, String pkg, String component, String mode, Rect bounds,
                        boolean active) {
                    return new TaskRepository.TaskEntry(id, id, pkg, component, mode, bounds, false, active);
                }
                /** A window MagicDesk frames, in a root with frame task {@code frame}. */
                static TaskRepository.TaskEntry framed(int id, int frame, Rect bounds, Rect content) {
                    return new TaskRepository.TaskEntry(id + 100, id, "com.example", "com.example/.MainActivity",
                            "undefined", bounds, false, true, frame, content);
                }
                static TaskRepository.TaskEntry home(int id) {
                    return new TaskRepository.TaskEntry(id, id, "com.example", "com.example/.HomeActivity",
                            "fullscreen", WORK_AREA, true, false);
                }
                static List<ShellTaskCatalog.Task> publish(TaskRepository.TaskEntry... entries) {
                    Fixture shell = new Fixture();
                    shell.update(new TaskRepository.Snapshot(true, List.of(entries)));
                    check(shell.catalog.available(), "the catalog is unavailable");
                    return shell.catalog.snapshot().stream().map(ShellTaskCatalog.Window::task).toList();
                }
                static List<Integer> ids(List<ShellTaskCatalog.Task> tasks) {
                    return tasks.stream().map(ShellTaskCatalog.Task::taskId).toList();
                }
                public static void verify() throws Exception {
                """ + scenario + """
                }
                """ + RuntimeSourceFixture.methods("DesktopShellTasks", "update", "identity", "maximized", "bounded")
                        .replace("android.graphics.Rect", "Rect"),
                "ShellTaskCatalog", "ShellChangeListeners", "ResourceCleanup", "WindowFrameGeometry", "ShellBounds");
    }
}
