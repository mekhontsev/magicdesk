package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class OwnedFocusFailureTest {
    @Test
    public void failedOwnedSubmissionNeverFallsBack() throws Exception {
        final String area = RuntimeSourceFixture.methods(
                "ShellFullscreenTaskArea", "focusStack", "ownsFocusTarget", "desktopFocusTasks");
        RuntimeSourceFixture.verify("""
                static class Log { static void d(String tag, String text) {} static void w(String tag, String text) {} static void w(String tag, String text, Throwable error) {} }
                static class HiddenTaskApi {
                    record DisplayTasks(Object service, int display) {
                        Object require(int task) { return task; }
                        Object find(int task) { return task; }
                    }
                    static int getTaskWindowingMode(Object task) { return 5; }
                }
                static class FrameworkTaskSnapshot {
                    static final int WINDOWING_MODE_FREEFORM = 5, WINDOWING_MODE_MULTI_WINDOW = 6;
                }
                static class ShellDesktopTaskOwnership {
                    static final int WINDOWING_MODE_FREEFORM = 5;
                """ + RuntimeSourceFixture.methods("ShellDesktopTaskOwnership", "isWindowMode") + """
                }
                static int ownedSubmissions, rawSubmissions, samples, transfers, releases;
                static boolean loseOwnership, owned = true, useRaw, inputReady, present;
                static int commits, barriers;
                static int[] rawOrder;
                static class FrameworkWindowCommitBarrier {
                    static void awaitSystemTransitions() { barriers++; }
                }
                static class TaskWindowingCommand {
                    static void focusTasks(Object service, int display, int[] tasks) { rawSubmissions++; rawOrder = tasks; }
                }
                static class Ownership { boolean isDesktopHostTask(int task) { return false; } boolean isDesktopTask(Object task) { return owned && !task.equals(99); } }
                static class Planes {
                    ShellFullscreenTaskArea.FocusResult focusStack(Object service, int display, int[] tasks, Ownership owner, HiddenTaskApi.DisplayTasks snapshot) {
                        if (useRaw) return ShellFullscreenTaskArea.FocusResult.NOT_HANDLED;
                        ownedSubmissions++; throw new IllegalStateException("owned submission failed");
                    }
                }
                static class ShellFullscreenTaskArea {
                    enum FocusResult { NOT_HANDLED, DESKTOP_FOREGROUND, WORKSPACE_FOREGROUND, FULLSCREEN_FOREGROUND }
                    int mDisplayId = 4;
                    final Ownership mOwnership = new Ownership(); final Planes mPlanes = new Planes();
                    boolean concealForShowDesktop(int display) { return true; }
                """ + area + "}\n" + """
                static class DesktopWorkspaceCommand {
                    int displayId = 4, targetTaskId = 42; int[] backToFrontTaskIds = {42};
                    void validate() {} String operationName() { return "activate"; }
                    boolean concealsFullscreenPlanes() { return present; }
                }
                static class ShellDesktopFocusController {
                    static class CommitBarrier {}
                    static class FocusTransfer implements AutoCloseable {
                        final CommitBarrier barrier = new CommitBarrier();
                        public void close() { releases++; }
                    }
                    FocusTransfer beginFocusTransfer() {
                        transfers++; if (loseOwnership) owned = false; return new FocusTransfer();
                    }
                    boolean convergeAfterCommit(int task, CommitBarrier barrier, Runnable requester) {
                        check(task == 42 && samples > 0, "converged before submission");
                        commits++; return inputReady;
                    }
                }
                record Result(boolean success, String error) {
                    static Result success(int count) { return new Result(true, ""); }
                    static Result failure(int count, String error) { return new Result(false, error); }
                }
                static final String TAG = "test"; static final int WINDOWING_MODE_FREEFORM = 5;
                final Object mService = this;
                final ShellFullscreenTaskArea mFullscreenTaskArea = new ShellFullscreenTaskArea();
                final ShellDesktopFocusController mFocusController = new ShellDesktopFocusController();
                final Runnable mTaskSampleRequester = () -> samples++;
                public static void verify() throws Exception {
                    Result result = new Fixture().execute(new DesktopWorkspaceCommand());
                    check(!result.success, "failed submission acknowledged success");
                    check(ownedSubmissions == 1, "owned transaction count changed");
                    check(rawSubmissions == 0, "failed owner authorized raw fallback");
                    check(samples == 0, "failed owner requested convergence");
                    check(transfers == 1 && releases == 1, "failed owner leaked focus transfer");
                    check(result.error.contains("owned submission failed"), "owner failure was replaced");
                    loseOwnership = true;
                    result = new Fixture().execute(new DesktopWorkspaceCommand());
                    check(!result.success && result.error.contains("outside the desktop workspace"),
                            "lost ownership during transfer was ignored: " + result);
                    check(ownedSubmissions == 1 && rawSubmissions == 0 && samples == 0,
                            "changed ownership submitted or replayed");
                    check(transfers == 2 && releases == 2, "lost ownership leaked transfer");
                    owned = true; useRaw = true;
                    new ShellFullscreenTaskArea().focusStack(new Object(), 4, new int[]{17, 99, 42});
                    check(Arrays.equals(rawOrder, new int[]{17, 42}),
                            "fallback selected an unowned task: " + Arrays.toString(rawOrder));
                    check(commits == 0 && barriers == 0, "failed submission started verification");
                    loseOwnership = false;
                    for (boolean presentation : new boolean[]{false, true}) {
                        present = presentation;
                        for (boolean ready : new boolean[]{false, true}) {
                            inputReady = ready;
                            result = new Fixture().execute(new DesktopWorkspaceCommand());
                            check(result.success == ready, "submission success stood in for input focus");
                            if (!ready) check(result.error.contains("input focus"), "missing cause");
                        }
                    }
                    check(commits == 4 && barriers == 2 && transfers == releases,
                            "unexpected focus, presentation barrier, or transfer count");
                }
                """ + RuntimeSourceFixture.methods("ShellDesktopWorkspaceCoordinator",
                "execute", "applyPhysicalOrder", "usefulMessage"));
    }
}
