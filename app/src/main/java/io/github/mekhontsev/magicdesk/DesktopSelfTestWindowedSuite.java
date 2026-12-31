package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.check;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.require;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.POLL_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.STEP_TIMEOUT_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForTask;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForTaskAbsent;

import android.content.Context;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.KeyEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;

/** Observe both sides of each frame: the shell on the output and the Activity on its private display. */
final class DesktopSelfTestWindowedSuite {
    private final Context context;
    private final DesktopSelfTestResult result;
    private final ArrayList<Client> clients = new ArrayList<>();
    private ComposedDesktopActivity host;
    private ComposedWorkspace workspace;
    private int hostTask = -1;

    private record Client(int task, ApplicationDisplay display, String token, DesktopSelfTestFixtureAppearance appearance) {
        int source() { return display.id(); }
        @Override public String toString() { return "task=" + task + ", display=" + source(); }
    }

    DesktopSelfTestWindowedSuite(Context context, DesktopSelfTestResult result) {
        this.context = context;
        this.result = result;
    }

    void run(DesktopSelfTestTarget target, int displayId) throws DesktopSelfTestSteps.AbortSelfTest {
        require(result, "DESKTOP-001", "Start isolated Windowed desktop", () -> start(displayId));
        DesktopSelfTestPhoneInputGuard.protect(context, target, result);
        Client first = require(result, "FRAME-001", "Launch the first window", () ->
                open(DesktopSelfTestFixtureAppearance.PRIMARY));
        require(result, "FRAME-002", "Deliver input through the output to the client", () -> type(first, "1"));
        Client second = require(result, "FRAME-003", "Launch a second independent window", () ->
                open(DesktopSelfTestFixtureAppearance.SECONDARY));
        require(result, "FRAME-004", "Route input to the top window", () -> type(second, "2"));
        boolean capture = android.os.Build.VERSION.SDK_INT >= 34;
        result.add(capture ? DesktopSelfTestResult.State.PASS : DesktopSelfTestResult.State.NOT_TESTED,
                "FRAME-PIXELS", "Match both clients to rendered output",
                capture ? "observed both fixture colors on the output" : "logical display capture requires Android 14");
        require(result, "FRAME-005", "Switch overlapping windows with Alt+Tab", () -> {
            ui(() -> {
                key(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.ACTION_DOWN, KeyEvent.META_ALT_ON);
                try {
                    key(KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN, KeyEvent.META_ALT_ON);
                    key(KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP, KeyEvent.META_ALT_ON);
                    verify(host.selectingTask(), "Alt+Tab switcher did not open");
                } finally {
                    key(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.ACTION_UP, 0);
                }
            });
            return type(first, "3");
        });
        require(result, "FRAME-006", "Minimize from the taskbar and transfer focus", () -> {
            toggle(first);
            verify(!frame(first).task().visible, "minimized frame remained visible");
            return type(second, "4");
        });
        require(result, "FRAME-007", "Restore from the taskbar and reclaim input", () -> {
            toggle(first);
            return type(first, "5");
        });
        require(result, "FRAME-008", "Show desktop and restore the window stack", () -> {
            ui(host::toggleDesktopWorkspace);
            verify(!frame(first).task().visible && !frame(second).task().visible, "frames remained visible");
            ui(host::toggleDesktopWorkspace);
            verify(frame(second).task().visible, "background window was lost");
            return type(first, "6");
        });
        Rect floating = require(result, "FRAME-009", "Move and resize the client display", () -> {
            var before = frame(first).task().bounds;
            ui(() -> workspace.requireWindow(frame(first)).windowed(new RelativeWindowBounds(900, 600, 8000, 6200)));
            var after = visible(first).task().bounds;
            verify(!before.equals(after) && (before.width() != after.width() || before.height() != after.height()),
                    "window did not resize: " + before + " -> " + after);
            return after;
        });
        require(result, "FRAME-010", "Maximize within the work area and restore", () ->
                roundTrip(first, floating, DesktopWindowAction.MAXIMIZE, "7"));
        require(result, "FRAME-011", "Enter fullscreen and restore the floating window", () ->
                roundTrip(first, floating, DesktopWindowAction.FULLSCREEN, "8"));
        require(result, "FRAME-012", "Close the focused window and release its display", () -> {
            ui(() -> workspace.request(frame(first).task(), ShellTaskCatalog.Action.CLOSE));
            awaitReleased(first);
            verify(workspace.frames().size() == 1, "wrong window count after close");
            return type(second, "9");
        });
    }

    private String start(int id) throws Exception {
        var output = DesktopDisplayCatalog.require(id, null);
        var intent = ToolApplications.intent(context, "composed_desktop")
                .putExtra(DiagnosticsActivity.EXTRA_SELF_TEST_RUN_ID, result.runId());
        var ready = new java.util.concurrent.CompletableFuture<Void>();
        ToolApplications.open(context, intent, ToolLaunchTarget.display(id), output.uniqueId, error -> {
            if (error == null) ready.complete(null);
            else ready.completeExceptionally(error);
        });
        // EVENT_WAIT: the production host acknowledges this launch; expiry falls through to scoped cleanup.
        ready.get(2 * STEP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        host = ownedHost(id);
        verify(host != null, "windowed host did not register for this run");
        workspace = host.composedWindows();
        hostTask = host.getTaskId();
        waitForTask(id, hostTask, task -> task.visible && "fullscreen".equals(task.windowingMode));
        verify(BoundedStateAwaiter.awaitUnchecked(BoundedStateAwaiter.Reason.RUNTIME_READY,
                STEP_TIMEOUT_MILLIS, POLL_MILLIS, () -> AutomationMainThread.read(() ->
                        !workspace.area.isEmpty() && host.acceptsWorkspaceKeys()), state -> state),
                "window layer not ready");
        verify(!DesktopRuntimeBridge.hasWorkspace(id) && DesktopHomeRoleLease.snapshot() == null,
                "Windowed desktop acquired managed workspace or HOME");
        verify(StartEntryLauncher.placement(new StartDisplaySelector.Target(id, output.uniqueId)).desktop
                && !StartEntryLauncher.placement(new StartDisplaySelector.Target(id, output.uniqueId, "display")).desktop,
                "Start did not distinguish desktop and independent placement");
        return "display=" + id + ", host=" + hostTask;
    }

    private ComposedDesktopActivity ownedHost(int id) {
        var activity = BuiltInWindowRegistry.composed(id, null);
        return activity != null && activity.selfTestRunId() == result.runId() ? activity : null;
    }

    private Client open(DesktopSelfTestFixtureAppearance appearance) throws Exception {
        int output = workspace.output.id;
        String token = "frame-" + result.runId() + "-" + appearance.name();
        var intent = TaskDisplayAreaLaunchCommand.createSelfTestIntent(output, token, false, appearance);
        var launch = new DesktopActivityLaunchResult.Awaiter();
        ui(() -> workspace.openBuiltIn(intent, appearance.name(),
                DesktopLaunchPresentation.forMode(DesktopLaunchMode.WINDOWED), launch));
        var observed = launch.await(2 * STEP_TIMEOUT_MILLIS);
        if (!observed.succeeded()) throw observed.asException();
        var frame = BuiltInWindowRegistry.composedFrame(observed.taskId);
        verify(frame != null && frame.workspace() == workspace, "task not present in this workspace");
        int source = frame.sourceId();
        verify(source > 0 && source != output && clients.stream().noneMatch(c -> c.source() == source),
                "private display not independent: " + source);
        var display = AutomationMainThread.read(() -> workspace.requireWindow(frame).projection.source());
        var client = new Client(observed.taskId, display, token, appearance);
        clients.add(client);
        verify(display.id() == source && display.present(), "private display not observed: " + source);
        var sibling = ToolApplications.windowPlacement(source, observed.taskId);
        verify(sibling.target().desktop && sibling.target().displayId == output
                && workspace.output.uniqueId.equals(sibling.uniqueId()), "child tool targeted private client display");
        DesktopSelfTestFixtureState.awaitFirstFrame(context, token, source, "fullscreen");
        return client;
    }

    private ComposedWorkspace.Frame frame(Client client) {
        var frame = BuiltInWindowRegistry.composedFrame(client.task);
        verify(frame != null && frame.workspace() == workspace && frame.sourceId() == client.source(),
                "lost task or private display: " + client);
        return frame;
    }

    private ComposedWorkspace.Frame visible(Client client) throws IOException {
        var frame = frame(client);
        var content = frame.content();
        verify(frame.task().visible && frame.task().active && !content.isEmpty(), "not active: " + client);
        var clientArea = new Rect(0, 0, Math.max(320, content.width()), Math.max(320, content.height()));
        waitForTask(client.source(), client.task, task -> task.visible && DesktopSelfTestComponents.isFixtureTask(task)
                && DesktopSelfTestGeometry.matches(task.bounds, clientArea));
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            DesktopSelfTestInputSuite.awaitFixtureColor(DesktopCaptureTarget.sourceForWorkspace(workspace.output.id),
                    content.centerX(), content.top + content.height() / 3, client.appearance);
        }
        return frame;
    }

    private String type(Client client, String digit) throws IOException {
        visible(client);
        DesktopSelfTestFixtureState.clearText(context);
        DesktopSelfTestInputSuite.sendAndVerifyText(context, workspace.output.id, client.source(), client.token, digit);
        return client + ", digit=" + digit;
    }

    private String roundTrip(Client client, Rect original, DesktopWindowAction action, String digit) throws Exception {
        boolean fullscreen = action == DesktopWindowAction.FULLSCREEN;
        ui(() -> host.arrangeTask(frame(client).task(), action));
        var changed = visible(client);
        var expected = AutomationMainThread.read(() -> new Rect(fullscreen ? workspace.viewport : workspace.area));
        verify(changed.arrangement() == action && expected.equals(changed.task().bounds),
                action + ": expected " + expected + ", got " + changed.task().bounds);
        ui(() -> host.arrangeTask(frame(client).task(), DesktopWindowAction.RESTORE));
        var restored = frame(client);
        verify(restored.arrangement() == null && original.equals(restored.task().bounds),
                "floating bounds changed: " + original + " -> " + restored.task().bounds);
        return type(client, digit);
    }

    private void toggle(Client client) throws Exception {
        ui(() -> {
            var frame = frame(client);
            host.toggleTaskbarTask(workspace.requireWindow(frame).grant.app(), frame.task());
        });
    }

    private void key(int code, int action, int meta) {
        long now = SystemClock.uptimeMillis();
        host.dispatchKeyEvent(new KeyEvent(now, now, action, code, 0, meta));
    }

    private void ui(Runnable action) throws Exception {
        // EVENT_WAIT: complete the UI command before observing it; timeout fails the step.
        AutomationMainThread.submit(() -> {
            verify(ownedHost(workspace.output.id) == host, "windowed desktop changed");
            action.run();
            return null;
        }).get(STEP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
    }

    private void awaitReleased(Client client) throws IOException {
        waitForTaskAbsent(client.task);
        boolean present = BoundedStateAwaiter.awaitIo(BoundedStateAwaiter.Reason.DISPLAY_STATE,
                STEP_TIMEOUT_MILLIS, POLL_MILLIS, () -> {
                    try { return client.display.present(); }
                    catch (android.os.RemoteException e) { throw new IOException("lost display service", e); }
                }, value -> !value);
        verify(!present, "private display not released: " + client);
        verify(BuiltInWindowRegistry.composedFrame(client.task) == null, "stale frame: " + client);
    }

    void cleanup(int id, SimulatedDisplayLease lease) {
        check(result, "FRAME-CLEANUP-001", "Close the isolated shell with its remaining windows", () -> {
            // EVENT_WAIT: only the host tagged by this run may be removed, even after startup failure.
            int closing = AutomationMainThread.submit(() -> {
                var current = ownedHost(id);
                if (current == null) return hostTask;
                int task = current.getTaskId();
                current.finishAndRemoveTask();
                return task;
            }).get(STEP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            if (closing >= 0) waitForTaskAbsent(closing);
            verify(BoundedStateAwaiter.awaitUnchecked(BoundedStateAwaiter.Reason.TASK_REMOVAL,
                    STEP_TIMEOUT_MILLIS, POLL_MILLIS, () -> ownedHost(id) == null, gone -> gone),
                    "host still registered");
            return "host=" + closing;
        });
        for (Client client : clients) {
            check(result, "FRAME-CLEANUP-" + client.appearance, "Release private display and task", () -> {
                awaitReleased(client);
                return client;
            });
        }
        if (lease != null) {
            check(result, "DISPLAY-CLEANUP-001", "Restore the simulated display setting", () -> {
                verify(ownedHost(id) == null, "cannot remove a display with a live host");
                lease.close();
                if (id > 0) DesktopSelfTestDisplayRemovalSuite.waitForDisplayRemoval(id);
                DesktopSelfTestCleanup.verifyOverlayRestored();
                return "display=" + id;
            });
        }
    }

    private static void verify(boolean valid, String detail) {
        if (!valid) throw new IllegalStateException(detail);
    }
}
