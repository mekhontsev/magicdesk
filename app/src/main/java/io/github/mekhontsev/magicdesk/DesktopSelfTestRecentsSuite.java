package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.require;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.usefulMessage;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.findTaskById;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForTask;

import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.view.Display;

import java.io.IOException;

/**
 * Keeps Desktop windows on the home display through Android's recents trimming. Whenever a task
 * starts, Android trims recents: it removes, with its activities, a task of the home display that
 * sits behind HOME once the task is excluded from recents or falls outside the range that recents
 * shows. Every window sits behind HOME while the desktop is shown, as a minimized one does. A
 * window whose application excludes its task from recents is one that Android trims at once.
 *
 * <p>Android trims no task of another display; there the checks are NOT_TESTED.
 */
final class DesktopSelfTestRecentsSuite {
    private static final String FIXTURE_CLASS = DesktopSelfTestComponents.FIXTURE_CLASS;
    private static final String KEEP = "WINDOW-RECENTS-001";
    private static final String KEEP_LABEL =
            "Keep a hidden window that is excluded from recents when another window starts";
    private static final String SHOW = "WINDOW-RECENTS-002";
    private static final String SHOW_LABEL = "Show the kept window again through Desktop";
    private static final String STAGE_LAUNCH = "WINDOW-RECENTS-PREPARE-001";
    private static final String STAGE_HIDE = "WINDOW-RECENTS-PREPARE-002";

    private DesktopSelfTestRecentsSuite() {
    }

    static void run(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final DesktopSelfTestGeometry geometry) throws DesktopSelfTestSteps.AbortSelfTest {
        if (displayId != Display.DEFAULT_DISPLAY) {
            skip(result, DesktopSelfTestResult.State.NOT_TESTED,
                    "Android trims the recents of the home display only, not of display "
                            + displayId);
            return;
        }
        final DesktopSessionSnapshot session = DesktopRuntimeBridge.getSessionSnapshot(displayId);
        if (session.activeWorkspaceDisplayId() != displayId || session.hostTaskId() < 0) {
            skip(result, DesktopSelfTestResult.State.NOT_TESTED, "desktop host is unavailable");
            return;
        }
        final boolean exemptable;
        try {
            exemptable = DesktopSelfTestRecentsCommand.AVAILABLE.equals(ShellAccess.run(
                    AppProcessCommand.run(DesktopSelfTestRecentsCommand.class.getName())).trim());
        } catch (IOException error) {
            skip(result, DesktopSelfTestResult.State.FAIL,
                    "could not probe recents trimming: " + usefulMessage(error));
            return;
        }
        if (!exemptable) {
            // A known platform limit, not a pass: the window closes there.
            skip(result, DesktopSelfTestResult.State.WARN, "Android before 15 QPR1 cannot exempt"
                    + " a window from recents trimming; such a hidden window closes");
            return;
        }
        final int hostTaskId = session.hostTaskId();
        final Rect bounds = geometry.leftWindow();
        DesktopSelfTestSteps.scenario(result, "WINDOW-RECENTS", "Recents trimming", () -> {
            final Kept kept = require(result, KEEP, KEEP_LABEL,
                    () -> keep(context, displayId, hostTaskId, bounds, geometry.rightWindow()));
            require(result, SHOW, SHOW_LABEL, () -> show(displayId, kept.taskId(), bounds));
        }, () -> {
            DesktopSelfTestCleanup.removeFixtureTasks();
            return "fixtures closed";
        });
    }

    private static void skip(
            final DesktopSelfTestResult result,
            final DesktopSelfTestResult.State state,
            final String reason) {
        result.add(state, KEEP, KEEP_LABEL, reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, SHOW, SHOW_LABEL, reason);
    }

    /**
     * Starts a window at {@code bounds} whose application excludes its task from recents, shows
     * the desktop, which hides the window behind HOME, and starts another window at
     * {@code otherBounds}, after whose start Android trims recents. The hidden window keeps its
     * task; {@link #show} then shows it again, which a window that Android trimmed later cannot.
     */
    private static Kept keep(
            final Context context,
            final int displayId,
            final int hostTaskId,
            final Rect bounds,
            final Rect otherBounds) throws IOException {
        // Each stage of the task-stack guard holds one transition of each window.
        DesktopSelfTestHostObserver.stage(STAGE_LAUNCH);
        final int taskId = launchFixture(context, displayId, bounds, true);
        DesktopSelfTestHostObserver.stage(STAGE_HIDE);
        DesktopSelfTestInputSuite.showDesktopThroughRuntime(displayId, hostTaskId);
        waitForTask(displayId, taskId, task -> !task.visible);
        DesktopSelfTestHostObserver.stage(KEEP);
        final int otherTaskId = launchFixture(context, displayId, otherBounds, false);
        // Android trims recents when an activity reports idle after the other task started,
        // as a rule just after its first frame; a window trimmed later cannot show again.
        DesktopSelfTestInputSuite.restoreTaskFocus(displayId, otherTaskId);
        final TaskStackParser.Entry window = findTaskById(
                DesktopSelfTestTasks.readStack(), taskId);
        if (window == null || window.displayId != displayId) {
            throw new IOException("hidden window " + taskId + " closed when window "
                    + otherTaskId + " started");
        }
        if (window.visible) {
            throw new IOException("hidden window " + taskId + " showed when window "
                    + otherTaskId + " started, so it never waited behind HOME");
        }
        return new Kept(taskId, otherTaskId);
    }

    /** Shows the kept window again through Desktop's focus gateway, at {@code bounds}. */
    private static String show(
            final int displayId,
            final int taskId,
            final Rect bounds) throws IOException {
        DesktopSelfTestInputSuite.restoreTaskFocus(displayId, taskId);
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        waitForTask(displayId, taskId, task -> task.visible && presentation.floating(task)
                && DesktopSelfTestGeometry.matches(task.bounds, bounds));
        return "task=" + taskId + ", bounds=" + DesktopSelfTestGeometry.format(bounds);
    }

    /** Starts a fixture window at {@code bounds} on the desktop and returns its task. */
    private static int launchFixture(
            final Context context,
            final int displayId,
            final Rect bounds,
            final boolean excludedFromRecents) throws IOException {
        DesktopSelfTestFixtureState.clearLaunchMarkers(context);
        final String token = "recents-" + Long.toHexString(System.nanoTime());
        final Intent intent = TaskDisplayAreaLaunchCommand.createSelfTestIntent(displayId, token,
                false, excludedFromRecents
                        ? DesktopSelfTestFixtureAppearance.PRIMARY
                        : DesktopSelfTestFixtureAppearance.SECONDARY);
        if (excludedFromRecents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        }
        final DesktopTaskLaunchProbe.Observation observation =
                DesktopSelfTestTasks.launchWindowedAndObserve(
                        displayId, bounds, FIXTURE_CLASS, intent);
        DesktopSelfTestFixtureState.awaitFirstFrame(context, token, displayId);
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        waitForTask(displayId, observation.taskId, task -> task.visible
                && presentation.floating(task)
                && DesktopSelfTestGeometry.matches(task.bounds, bounds));
        return observation.taskId;
    }

    /** A hidden window that Android kept when {@code otherTaskId}'s window started. */
    private record Kept(int taskId, int otherTaskId) {
        @Override public String toString() {
            return "task=" + taskId + " kept behind HOME when task=" + otherTaskId + " started";
        }
    }
}
