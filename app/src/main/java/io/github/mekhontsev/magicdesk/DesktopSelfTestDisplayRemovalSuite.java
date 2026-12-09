package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.check;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.POLL_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.STEP_TIMEOUT_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.findTaskById;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.findDesktopTaskOnAnyDisplay;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForTask;

import android.content.Intent;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.Display;

import java.io.IOException;
import java.util.Set;

/** Verifies runtime cleanup after an owned simulated display disappears. */
final class DesktopSelfTestDisplayRemovalSuite {
    private DesktopSelfTestDisplayRemovalSuite() {
    }

    static void run(
            final DesktopSelfTestResult result,
            final int displayId,
            final SimulatedDisplayLease lease) {
        final Integer removedTask = check(result, "DISPLAY-REMOVAL-001",
                "Remove a live simulated desktop display", () -> {
            if (lease == null) {
                throw new IOException("simulated display lease is unavailable");
            }
            // This suite owns its removal fixture. Earlier window tests are
            // free to finish every task they create, including through Back.
            final int fixtureTaskId = launchFullscreenFixture(displayId);
            final var stack = DesktopSelfTestTasks.readStack();
            final TaskStackParser.Entry fixture = findTaskById(
                    stack, fixtureTaskId);
            if (fixture == null || fixture.displayId != displayId) {
                throw new IOException(
                        "no live removal fixture on display " + displayId);
            }
            if (!"fullscreen".equals(fixture.windowingMode)) {
                throw new IOException("fixture task " + fixture.taskId
                        + " was not fullscreen before display removal");
            }
            final WindowTransitionHealthDiagnostics.IdleResult idle =
                    WindowTransitionHealthDiagnostics.awaitDisplayIdle(
                            MagicDeskApplication.applicationContext(),
                            displayId,
                            STEP_TIMEOUT_MILLIS);
            if (!idle.idle) {
                throw new IOException(
                        "window transitions did not finish on display "
                                + displayId + ": " + idle.detail);
            }
            if (!hasFullscreenTaskArea(displayId)) {
                throw new IOException("fullscreen fixture has no observable plane on display " + displayId);
            }
            DesktopSelfTestRunState.checkpoint();
            DesktopSelfTestRunState.expectSessionClose(result.runId(), displayId);
            lease.close();
            waitForDisplayRemoval(displayId);
            return fixtureTaskId;
        }, id -> "display=" + displayId + ", tasks=[" + id + "]");
        if (removedTask == null) {
            addSkipped(result, "simulated display removal failed");
            return;
        }

        check(result, "DISPLAY-REMOVAL-002", "Release desktop runtime after display removal",
                () -> waitForRuntimeRelease(displayId));
        check(result, "DISPLAY-REMOVAL-003", "Keep migrated phone tasks out of freeform",
                () -> waitForSafeTaskMigration(displayId, Set.of(removedTask)));
    }

    static void addNotTested(
            final DesktopSelfTestResult result,
            final String reason) {
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "DISPLAY-REMOVAL-001",
                "Remove a live simulated desktop display",
                reason);
        addSkipped(result, reason);
    }

    private static void addSkipped(
            final DesktopSelfTestResult result,
            final String reason) {
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "DISPLAY-REMOVAL-002",
                "Release desktop runtime after display removal",
                reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "DISPLAY-REMOVAL-003",
                "Keep migrated phone tasks out of freeform",
                reason);
    }

    private static int launchFullscreenFixture(final int displayId)
            throws IOException {
        final String token = "display-removal-"
                + Long.toHexString(System.nanoTime());
        final Intent intent = TaskDisplayAreaLaunchCommand
                .createSelfTestIntent(
                        displayId,
                        token,
                        false,
                        DesktopSelfTestFixtureAppearance.PRIMARY)
                .setAction(Intent.ACTION_VIEW);
        final Rect bounds = FloatingWindowController
                .getDefaultWindowBounds(displayId);
        final DesktopTaskLaunchProbe.Observation observation =
                DesktopSelfTestTasks.launchWindowedAndObserve(
                        displayId,
                        bounds,
                        DesktopSelfTestComponents.FIXTURE_CLASS,
                        intent);
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        waitForTask(
                displayId,
                DesktopSelfTestComponents.FIXTURE_CLASS,
                task -> task.taskId == observation.taskId
                        && task.visible
                        && presentation.floating(task)
                        && DesktopSelfTestGeometry.matches(
                                task.bounds, bounds));
        DesktopSelfTestInputSuite.enterFullscreenThroughShortcut(
                displayId, observation.taskId);
        waitForTask(
                displayId,
                DesktopSelfTestComponents.FIXTURE_CLASS,
                task -> task.taskId == observation.taskId
                        && task.visible
                        && "fullscreen".equals(task.windowingMode));
        return observation.taskId;
    }

    static void waitForDisplayRemoval(final int displayId)
            throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        do {
            if (!ExternalDisplayController.displayExists(displayId)) {
                return;
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.DISPLAY_STATE,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("display " + displayId + " remained available");
    }

    private static String waitForRuntimeRelease(final int displayId)
            throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        int activeDisplay = DesktopSelfTestRunState.preparedDisplayId();
        DesktopDisplayTarget target =
                DesktopRuntimeBridge.getDesktopTarget(displayId);
        TaskStackParser.Entry desktop = null;
        boolean fullscreenAreaPresent = true;
        do {
            final var stack = DesktopSelfTestTasks.readStack();
            activeDisplay = DesktopSelfTestRunState.preparedDisplayId();
            target = DesktopRuntimeBridge.getDesktopTarget(displayId);
            desktop = findDesktopTaskOnAnyDisplay(stack);
            if (activeDisplay != displayId
                    && target == null
                    && desktop == null) {
                fullscreenAreaPresent = hasFullscreenTaskArea(displayId);
                if (!fullscreenAreaPresent) return "display=" + displayId
                            + ", runtime=inactive, task-area=removed";
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.TASK_DISPLAY,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("runtime cleanup incomplete: active="
                + activeDisplay + ", target=" + target
                + ", desktop="
                + (desktop == null ? "absent" : desktop.taskId)
                + ", taskArea=" + fullscreenAreaPresent);
    }

    private static boolean hasFullscreenTaskArea(int displayId) throws IOException {
        return hasFullscreenTaskArea(displayId, ShellAccess.run("/system/bin/dumpsys activity containers"));
    }

    static boolean hasFullscreenTaskArea(int displayId, String hierarchy) throws IOException {
        if (!hierarchy.startsWith("ACTIVITY MANAGER CONTAINERS", dumpHeaderOffset(hierarchy))
                || !hierarchy.contains(" ROOT type=") || hierarchy.contains("DUMP TIMEOUT")) {
            throw new IOException("activity container hierarchy unavailable");
        }
        return hierarchy.contains(" " + ShellFullscreenTaskPlanes.slotNamePrefix(displayId));
    }

    /** Some firmware starts each dump with a {@code ---- TIME ... ----} line before its header. */
    private static int dumpHeaderOffset(String dump) {
        int start = 0;
        while (dump.startsWith("---- TIME ", start)) {
            int newline = dump.indexOf('\n', start);
            if (newline < 0) break;
            int end = dump.charAt(newline - 1) == '\r' ? newline - 1 : newline;
            if (!dump.startsWith(" ----", end - 5)) break;
            start = newline + 1;
        }
        return start;
    }

    private static String waitForSafeTaskMigration(
            final int removedDisplayId,
            final Set<Integer> taskIds) throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        String lastState = "unavailable";
        do {
            final var stack = DesktopSelfTestTasks.readStack();
            boolean settled = true;
            int phoneFullscreen = 0;
            final StringBuilder state = new StringBuilder();
            for (final Integer taskId : taskIds) {
                final TaskStackParser.Entry task = findTaskById(
                        stack, taskId.intValue());
                if (task == null) {
                    state.append(taskId).append("=removed,");
                    continue;
                }
                state.append(taskId).append("=display")
                        .append(task.displayId).append('/')
                        .append(task.windowingMode).append(',');
                if (task.displayId == removedDisplayId
                        || task.displayId != Display.DEFAULT_DISPLAY
                        || !"fullscreen".equals(task.windowingMode)) {
                    settled = false;
                } else {
                    phoneFullscreen++;
                }
            }
            for (final TaskStackParser.Entry task
                    : stack) {
                if (task.displayId == Display.DEFAULT_DISPLAY
                        && DesktopSelfTestComponents.isFixtureTask(task)
                        && !"fullscreen".equals(task.windowingMode)) {
                    settled = false;
                    state.append("phone-fixture=")
                            .append(task.taskId).append('/')
                            .append(task.windowingMode).append(',');
                }
            }
            lastState = state.length() == 0
                    ? "all removed" : state.toString();
            if (settled) {
                return lastState + " phoneFullscreen=" + phoneFullscreen;
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.TASK_HIERARCHY,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("unsafe migrated task state: " + lastState);
    }
}
