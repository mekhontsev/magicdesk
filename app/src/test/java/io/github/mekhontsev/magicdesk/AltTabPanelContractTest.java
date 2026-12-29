package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Keeps panel dismissal outside the asynchronous workspace acknowledgement. */
public final class AltTabPanelContractTest {
    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void sharedSelectionCommitsOnceForImmediateAndDeferredTasks() throws Exception {
        RuntimeSourceFixture.verify("static " + RuntimeSourceFixture.nestedClass("AltTabController", "AltTabController")
                + """
            static class AppItem {}
            static class R { static class string { static int status_switch_failed; } }
            static class TaskRepository {
                record TaskEntry(int taskId, boolean active, String packageName) {}
                record Snapshot(List<TaskEntry> tasks, boolean available, String error) {}
                interface SnapshotCallback { void onLoaded(Snapshot snapshot); }
            }
            static class DesktopSelfTestHostObserver {
                static void noteAltTabSelectionChanged(DesktopShellActivity host, int id) {}
                static void noteAltTabPanelShown(DesktopShellActivity host, int id) {}
            }
            static class DesktopShellActivity {
                final AltTabController mAltTabController = new AltTabController(this);
                final TaskRepository.Snapshot snapshot = new TaskRepository.Snapshot(List.of(
                        new TaskRepository.TaskEntry(17, true, "android"),
                        new TaskRepository.TaskEntry(32, false, "linux"),
                        new TaskRepository.TaskEntry(44, false, "android")), true, "");
                int focused = -1, shown;
                boolean visible, defer;
                Runnable deliver;
                boolean hasVisiblePanel() { return visible; }
                boolean isActivityUnavailable() { return false; }
                int getCurrentDisplayId() { return 7; }
                void runOnUiThread(Runnable r) { r.run(); }
                void captureInteractionStackForPanel() {}
                void clearInteractionVisibleTasks() {}
                void hideAllPanels() { visible = false; }
                boolean showAltTabPanel() { shown++; return visible = true; }
                void populateTaskOverview(TaskRepository.Snapshot list) {}
                TaskRepository.Snapshot getTaskSnapshot() { return snapshot; }
                TaskRepository.Snapshot setTaskSnapshot(TaskRepository.Snapshot s) { return s; }
                boolean isAltTabTask(TaskRepository.TaskEntry task) { return true; }
                List<AppItem> getLauncherApps() { return List.of(); }
                AppItem findOrLoadApp(List<AppItem> apps, TaskRepository.TaskEntry task) { return new AppItem(); }
                void focusTask(AppItem app, TaskRepository.TaskEntry task) {
                    check(!visible && !mAltTabController.isActive() && focused==-1, "wrong commit ownership");
                    focused = task.taskId;
                }
                void loadWorkspaceTasks(int id, TaskRepository.SnapshotCallback callback) {
                    deliver = () -> callback.onLoaded(snapshot);
                    if (!defer) deliver.run();
                }
                String getString(int id, String error) { return error; }
                void setStatus(String error) { throw new AssertionError(error); }
            """ + RuntimeSourceFixture.methods("DesktopShellActivity", "acceptsWorkspaceKeys") + """
            }
            public static void verify() {
                for (boolean defer : List.of(false,true)) {
                    var host = new DesktopShellActivity();
                    host.defer = defer;
                    var controller = host.mAltTabController;
                    controller.advance(false);
                    check(host.acceptsWorkspaceKeys(), "overview blocked Alt release");
                    controller.advance(false);
                    controller.finish();
                    if (defer) host.deliver.run();
                    controller.finish();
                    check(host.focused==44 && host.shown==(defer?0:1), "selection or delayed panel");
                    host.focused = -1;
                    controller.advance(true);
                    controller.reset();
                    host.visible = true;
                    if (defer) host.deliver.run();
                    controller.finish();
                    check(host.focused==-1 && !host.acceptsWorkspaceKeys(), "cancelled selection captured panel keys");
                }
            }
            """);
    }

    @Test
    public void finishDismissesPanelBeforeSubmittingActivation() throws Exception {
        final String source = source("AltTabController");
        final String finish = source.substring(
                source.indexOf("    void finish() {"),
                source.indexOf("    void reset() {"));
        final int submit = finish.indexOf("mActivity.focusTask(app, target);");
        assertTrue("selection must use the normal focus gateway", submit >= 0);
        final String selected = finish.substring(
                finish.indexOf("final TaskRepository.TaskEntry target"), submit);
        RuntimeSourceFixture.assertOrder(selected, "reset();", "mActivity.hideAllPanels();", "if (app == null)");
        assertFalse("completion must not dismiss a later selection",
                finish.contains("mActivity::hideAllPanels"));
    }

    @Test
    public void selectionDoesNotExposeDelayedPanelCompletion() throws Exception {
        assertFalse(source("DesktopShellActivity").contains(
                "mAppTasks.focusTask(app, task, completion)"));
        final String source = source("AppTaskController");
        final String focus = source.substring(
                source.indexOf("    void focusTask("),
                source.indexOf("    private void focusTaskOnSuccess("));
        assertFalse(focus.contains("Runnable completion"));
        assertTrue(focus.contains("focusTaskWithResult(app, task, null);"));
    }

    @Test
    public void releaseDuringSnapshotLoadDoesNotFlashPanel() throws Exception {
        final String source = source("AltTabController");
        assertTrue(source.contains("if (mLoadInProgress) {\n"
                + "            mCommitPending = true;\n"
                + "            return;\n"
                + "        }"));
        assertTrue(source.contains("if (mCommitPending) {\n"
                + "                        finish();\n"
                + "                    } else if (!mActivity.showAltTabPanel())"));
    }

    @Test
    public void sourceReaderNormalizesWindowsLineEndings() throws Exception {
        final String expected = source("AltTabController");
        final Path windowsSource = temporary.newFile("AltTabController.java").toPath();
        Files.writeString(windowsSource, expected.replace("\n", "\r\n"));

        assertEquals(expected, readSource(windowsSource));
    }

    private static String source(final String className) throws Exception {
        return readSource(Path.of(
                "src/main/java/io/github/mekhontsev/magicdesk/"
                        + className + ".java"));
    }

    private static String readSource(final Path path) throws Exception {
        // Contract checks must not depend on the checkout's line endings.
        return String.join("\n", Files.readAllLines(path));
    }
}
