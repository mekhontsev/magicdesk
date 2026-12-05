package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class FullscreenLaunchWorkspaceTest {
    @Test
    public void workspaceExcludesOnlyTheTaskActuallySelectedForReuse() throws Exception {
        RuntimeSourceFixture.verify("""
                enum DesktopTaskInstancePolicy { REUSE_EXISTING, CREATE_NEW }
                record Profile(int userId) {}
                record AppItem(Profile profile) {}
                record FullscreenTaskSource(String launchTarget, DesktopTaskInstancePolicy instancePolicy,
                        int preferredTaskId) {}
                static class TaskRepository { record TaskEntry(int id, int user, String pkg) {} }
                static class ShellAccess { static boolean ready = true; static boolean isReady() { return ready; } }
                static class ExistingTaskController {
                    record ReuseResult(boolean found, int taskId) {
                        static ReuseResult notFound() { return new ReuseResult(false, -1); }
                    }
                    static int calls;
                    static ReuseResult reuseFullscreen(int user, String target, int display, int preferred, int dpi) {
                        check(user == 11 && target.equals("fixture") && display == 9, "lost launch scope");
                        calls++;
                        return preferred == 90 ? ReuseResult.notFound() : new ReuseResult(true, 43);
                    }
                }
                static class MagicDeskRuntime {
                    static List<Integer> saved;
                    static DesktopDisplayTaskState.Capture beginFullscreenTransition(int display, List<TaskRepository.TaskEntry> tasks, int exclude) {
                        saved = tasks.stream().map(TaskRepository.TaskEntry::id).filter(id -> id != exclude).toList();
                        return ok -> {};
                    }
                }
                static class DesktopDisplayTaskState { interface Capture { void finish(boolean success); } }
                public static void verify() throws Exception {
                    var app = new AppItem(new Profile(11));
                    var visible = List.of(new TaskRepository.TaskEntry(41, 0, "fixture"),
                            new TaskRepository.TaskEntry(42, 11, "fixture"),
                            new TaskRepository.TaskEntry(43, 11, "fixture"));
                    beginFullscreenLaunch(app, 9, new FullscreenTaskSource("fixture",
                            DesktopTaskInstancePolicy.CREATE_NEW, -1), 240, visible);
                    check(ExistingTaskController.calls == 0 && MagicDeskRuntime.saved.equals(List.of(41,42,43)),
                            "new task dropped a visible peer or queried reuse");
                    beginFullscreenLaunch(app, 9, new FullscreenTaskSource("fixture",
                            DesktopTaskInstancePolicy.REUSE_EXISTING, 43), 240, visible);
                    check(ExistingTaskController.calls == 1 && MagicDeskRuntime.saved.equals(List.of(41,42)),
                            "wrong profile or instance excluded");
                    for (boolean shellReady : List.of(true, false)) {
                        MagicDeskRuntime.saved = null;
                        ShellAccess.ready = shellReady;
                        try {
                            beginFullscreenLaunch(app, 9, new FullscreenTaskSource("fixture",
                                    DesktopTaskInstancePolicy.REUSE_EXISTING, 90), 240, visible);
                            throw new AssertionError("missing explicit target accepted");
                        } catch (IOException expected) {
                            check(MagicDeskRuntime.saved == null, "failed selection changed workspace");
                        }
                    }
                    check(ExistingTaskController.calls == 2, "unexpected reuse query");
                }
                """ + RuntimeSourceFixture.nestedClass("AppTaskController", "FullscreenLaunch")
                        + RuntimeSourceFixture.methods("AppTaskController", "beginFullscreenLaunch"));
    }
}
