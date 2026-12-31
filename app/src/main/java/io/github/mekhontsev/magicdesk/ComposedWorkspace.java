package io.github.mekhontsev.magicdesk;

import android.content.Intent;
import android.graphics.Rect;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/** UI-owned z order and focus. A single ordered worker owns all display and viewer leases. */
final class ComposedWorkspace implements AutoCloseable {
    final String id = java.util.UUID.randomUUID().toString();
    final DesktopShellActivity host;
    final DesktopDisplayInfo output;
    final DesktopUiFactory ui;
    final Handler main = new Handler(Looper.getMainLooper());
    final Handler worker;
    final Rect area = new Rect();
    final Rect viewport = new Rect();
    private final WindowLayer layer;
    ShellAppearance.Shape shape;
    record Frame(ComposedWorkspace workspace, TaskRepository.TaskEntry task, Rect content, int sourceId,
            DesktopWindowAction arrangement, RelativeWindowBounds normal) {
        ToolLaunchTarget target() {
            return DesktopEngine.resolveToolTarget("desktop", task.displayId);
        }

        boolean belongsTo(ToolLaunchTarget target, String uniqueId) {
            return target.desktop && target.displayId == task.displayId
                    && (uniqueId == null || uniqueId.equals(workspace.output.uniqueId));
        }

        boolean matches(TaskRepository.TaskEntry requested) {
            return task.taskId == requested.taskId && task.userId == requested.userId
                    && task.packageName.equals(requested.packageName)
                    && (requested.displayId == task.displayId || requested.displayId == sourceId);
        }

        void present(ToolLaunchTarget target, String uniqueId, DesktopLaunchPresentation presentation,
                DesktopActivityLaunchResult.Completion done) {
            workspace.host.runOnUiThread(() -> {
                final ComposedWindow window;
                try {
                    if (!belongsTo(target, uniqueId))
                        throw new IllegalStateException("Window belongs to a different desktop");
                    window = workspace.requireWindow(this);
                } catch (RuntimeException error) {
                    done.onComplete(DesktopActivityLaunchResult.failed(error));
                    return;
                }
                workspace.present(window, presentation, null, done);
            });
        }

        ToolApplications.WindowPlacement placement() {
            var mode = task.isFreeform() ? DesktopLaunchMode.WINDOWED : DesktopLaunchMode.FULLSCREEN;
            return new ToolApplications.WindowPlacement(target(), workspace.output.uniqueId,
                    new DesktopLaunchPresentation(mode, task.isFreeform() ? normal : null,
                            DesktopTaskInstancePolicy.CREATE_NEW, -1));
        }
    }
    private volatile List<Frame> frames = List.of();
    List<Frame> frames() { return frames; }

    // Both Task Manager and automation see a frame once, at its logical output.
    static java.util.Map<Integer, Frame> frameIndex() {
        var frames = new java.util.LinkedHashMap<Integer, Frame>();
        for (var workspace : BuiltInWindowRegistry.composedWorkspaces())
            for (var frame : workspace.frames()) frames.put(frame.task().taskId, frame);
        return frames;
    }

    static TaskRepository.Snapshot project(TaskRepository.Snapshot raw,
            java.util.Map<Integer, Frame> frames) {
        if (raw == null || !raw.available || frames.isEmpty()) return raw;
        var tasks = new ArrayList<TaskRepository.TaskEntry>();
        for (var frame : frames.values()) tasks.add(frame.task());
        for (var task : raw.tasks) if (!frames.containsKey(task.taskId)) tasks.add(task);
        return new TaskRepository.Snapshot(tasks, raw.phoneTasks, true, "");
    }

    private final List<ComposedWindow> stack = new ArrayList<>();
    private final KeyboardShortcutStateMachine shortcuts = new KeyboardShortcutStateMachine();
    private ComposedWindow active;
    private final List<ComposedWindow> hidden = new ArrayList<>();
    private final Runnable appearanceChanged = this::layout;
    private boolean closed;
    private int inputGeneration;

    ComposedWorkspace(DesktopShellActivity host, DesktopDisplayInfo output) {
        this.host = host;
        this.output = output;
        ui = new DesktopUiFactory(host);
        layer = new WindowLayer(host);
        var thread = new HandlerThread("MagicDeskWorkspace");
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    // The workspace owns the resize hit region outside each frame. Stop at
    // the first covering window so a resize never reaches through a client.
    private final class WindowLayer extends FrameLayout {
        private ComposedWindow.Drag resize;
        private ComposedWindow hit;

        void removed(ComposedWindow window) {
            if (hit == window) hit = null;
            if (resize != null && resize.owner() == window) resize = null;
        }

        WindowLayer(DesktopShellActivity host) { super(host); }

        private int edges(MotionEvent event) {
            hit = null;
            int reach = ui.dp(event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER ? 12 : 6);
            for (int i = stack.size() - 1; i >= 0; i--) {
                var window = stack.get(i);
                if (window.minimized) continue;
                int x = (int) Math.floor(event.getX() - window.getX());
                int y = (int) Math.floor(event.getY() - window.getY());
                int edge = window.edges(x, y, reach);
                if (edge != 0) { hit = window; return edge; }
                if (x >= 0 && x < window.getWidth() && y >= 0 && y < window.getHeight()) break;
            }
            return 0;
        }

        @Override public PointerIcon onResolvePointerIcon(MotionEvent event, int index) {
            int type = switch (edges(event)) {
                case WorkspaceGeometry.LEFT, WorkspaceGeometry.RIGHT -> PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW;
                case WorkspaceGeometry.TOP, WorkspaceGeometry.BOTTOM -> PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW;
                case WorkspaceGeometry.LEFT | WorkspaceGeometry.TOP, WorkspaceGeometry.RIGHT | WorkspaceGeometry.BOTTOM
                        -> PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW;
                case 0 -> 0;
                default -> PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW;
            };
            return type == 0 ? super.onResolvePointerIcon(event, index) : PointerIcon.getSystemIcon(getContext(), type);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                int edges = edges(event);
                resize = edges == 0 ? null : hit.new Drag(edges);
                if (resize != null) activate(hit);
            }
            if (resize == null) return super.dispatchTouchEvent(event);
            resize.onTouch(this, event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) resize = null;
            return true;
        }
    }

    void attach(FrameLayout root) {
        root.addView(layer, new FrameLayout.LayoutParams(-1, -1));
        AppearanceStore.listen(appearanceChanged);
        layer.addOnLayoutChangeListener((v, l, t, r, b, pl, pt, pr, pb) -> layout());
    }

    void layout() {
        if (closed || layer.getWidth() == 0 || layer.getHeight() == 0) return;
        Rect target = host.getDesktopWorkAreaBounds();
        Rect content = host.getDesktopViewport().contentBounds();
        if (!content.intersect(0, 0, layer.getWidth(), layer.getHeight()) || !target.intersect(content)) return;
        var style = AppearanceStore.current(host).shape();
        if (viewport.equals(content) && area.equals(target) && style.equals(shape)) return;
        shape = style;
        viewport.set(content);
        area.set(target);
        for (var window : stack) window.place();
        publish();
    }

    WorkspaceGeometry geometry() {
        return new WorkspaceGeometry(area.width(), area.height(), ui.dp(182), ui.dp(128));
    }

    int offset(ComposedWindow window) { return ui.dp(18) * (stack.indexOf(window) % 5); }

    void openBuiltIn(Intent intent, String label, DesktopLaunchPresentation presentation,
            DesktopActivityLaunchResult.Completion completion) {
        var target = intent.getComponent() == null ? null
                : BuiltInDesktopAppCatalog.windowTarget(intent.getComponent().getClassName());
        if (target == null) { unavailable(label, completion); return; }
        var app = new AppItem(host.appProfile(), label, host.getPackageName(), true,
                AppItem.FULLSCREEN_REASON_NONE, null, target);
        open(app, intent, presentation, null, completion);
    }

    void unavailable(String label, DesktopActivityLaunchResult.Completion completion) {
        reject(completion, new IllegalStateException(host.getString(R.string.status_desktop_launch_unavailable, label)));
    }

    void open(AppItem app, Intent builtIn, DesktopLaunchPresentation presentation,
            Runnable prepared, DesktopActivityLaunchResult.Completion completion) {
        if (closed || area.isEmpty() || host.isActivityUnavailable()) { unavailable(app.label, completion); return; }
        host.hideAllPanels();
        var context = host.getApplicationContext();
        worker.post(() -> {
            try {
                AppProfile.requireCurrent(context, app.identity);
                var tool = BuiltInDesktopAppCatalog.find(app.launchTarget);
                var intent = tool != null && builtIn == null ? app.launchTarget.resolve(context.getPackageManager()) : builtIn;
                var grant = intent == null ? AndroidWindowTarget.resolve(context, app)
                        : AndroidWindowTarget.builtIn(context, app, intent);
                main.post(() -> admit(grant, presentation, prepared, completion));
            } catch (Exception | LinkageError error) { main.post(() -> reject(completion, error)); }
        });
    }

    private void admit(AndroidWindowTarget grant, DesktopLaunchPresentation presentation, Runnable prepared,
            DesktopActivityLaunchResult.Completion completion) {
        if (closed || host.isActivityUnavailable()) { unavailable(grant.app().label, completion); return; }
        var task = grant.task();
        for (int i = stack.size() - 1; i >= 0; i--) {
            var window = stack.get(i);
            if (!window.grant.installation().equals(grant.installation())) continue;
            if (task == null && (grant.builtIn() != null
                    || presentation.instancePolicy == DesktopTaskInstancePolicy.CREATE_NEW)) continue;
            if (task != null && task.taskId != window.task) continue;
            present(window, presentation, prepared, completion);
            return;
        }
        Runnable create = () -> {
            if (closed || host.isActivityUnavailable()) { unavailable(grant.app().label, completion); return; }
            var window = new ComposedWindow(this, grant, presentation, result -> {
                if (result.succeeded() && prepared != null) prepared.run();
                if (completion != null) completion.onComplete(result);
                else if (!result.succeeded() && !closed) report(result.asException());
            });
            layer.addView(window, new FrameLayout.LayoutParams(1, 1));
            stack.add(window);
            window.place();
            activate(window);
        };
        if (task == null) { create.run(); return; }
        Runnable cancel = () -> reject(completion, new java.util.concurrent.CancellationException());
        if (!host.showDesktopDialog(owner -> UiDialogs.builder(owner).setTitle(grant.app().label)
                .setMessage(host.getString(R.string.display_move_task, task.displayId, task.taskId))
                .setPositiveButton(android.R.string.ok, (dialog, id) -> create.run())
                .setNegativeButton(android.R.string.cancel, (dialog, id) -> cancel.run())
                .setOnCancelListener(dialog -> cancel.run()).create())) cancel.run();
    }

    ComposedWindow requireWindow(Frame frame) {
        var window = find(frame.task());
        if (closed || frame.workspace() != this || BuiltInWindowRegistry.composed(output.id, output.uniqueId) != host
                || window == null || window.projection.sourceId() != frame.sourceId()) {
            throw new IllegalStateException("Window no longer belongs to this desktop");
        }
        return window;
    }

    void present(ComposedWindow window, DesktopLaunchPresentation presentation, Runnable prepared,
            DesktopActivityLaunchResult.Completion completion) {
        activate(window);
        if (prepared != null) prepared.run();
        if (presentation.mode == DesktopLaunchMode.FULLSCREEN) window.apply(DesktopWindowAction.FULLSCREEN);
        else if (presentation.mode == DesktopLaunchMode.WINDOWED) window.windowed(presentation.bounds);
        if (completion != null) completion.onComplete(window.task < 0
                ? DesktopActivityLaunchResult.unmanagedAccepted(output.id)
                : DesktopActivityLaunchResult.observedTask(window.task, output.id, true));
    }

    private void reject(DesktopActivityLaunchResult.Completion completion, Throwable error) {
        if (completion != null) completion.onComplete(DesktopActivityLaunchResult.failed(error));
        else if (!(error instanceof java.util.concurrent.CancellationException)) report(error);
    }

    void report(Throwable error) {
        if (closed || host.isActivityUnavailable()) return;
        var message = ShellAccess.usefulMessage(error);
        host.setErrorStatus("WINDOW-001", message, "Private display", error);
        Toast.makeText(host, message, Toast.LENGTH_LONG).show();
    }

    void activate(ComposedWindow window) {
        if (closed || window == active || !stack.remove(window)) return;
        hidden.clear();
        if (active != null) active.active(false);
        active = window;
        stack.add(window);
        window.bringToFront();
        visible(window, true);
        window.active(true);
        for (int i = 0; i < stack.size(); i++) stack.get(i).projection.order(i - stack.size());
        publish();
    }

    void deactivate() {
        if (active == null) return;
        active.active(false);
        active = null;
        publish();
    }

    private void visible(ComposedWindow window, boolean shown) {
        if (window.minimized == !shown) return;
        window.minimized = !shown;
        window.setVisibility(shown ? View.VISIBLE : View.INVISIBLE);
        window.projection.visible(shown);
    }

    void minimize(ComposedWindow window) {
        visible(window, false);
        if (active == window) activateNext();
        else publish();
    }

    private void activateNext() {
        if (active != null) active.active(false);
        active = null;
        for (int i = stack.size() - 1; i >= 0; i--) {
            var next = stack.get(i);
            if (!next.minimized) { activate(next); return; }
        }
        publish();
    }

    void showDesktop() {
        host.hideAllPanels();
        if (!hidden.isEmpty()) {
            for (var window : hidden) visible(window, true);
            hidden.clear();
            activateNext();
        } else {
            for (var window : stack) if (!window.minimized) {
                hidden.add(window);
                visible(window, false);
            }
            if (active == null) publish();
            else deactivate();
        }
    }

    void remove(ComposedWindow window, Throwable error) {
        if (!stack.remove(window)) return;
        hidden.remove(window);
        if (active == window) active = null;
        layer.removed(window);
        layer.removeView(window);
        window.release(error);
        if (!closed && active == null) activateNext();
        else publish();
    }

    void publish() {
        if (closed) return;
        var tasks = new ArrayList<TaskRepository.TaskEntry>();
        var next = new ArrayList<Frame>();
        for (int i = stack.size() - 1; i >= 0; --i) {
            var window = stack.get(i);
            if (window.task < 0) continue;
            var task = window.entry();
            tasks.add(task);
            next.add(new Frame(this, task, window.clientBounds(task.bounds), window.projection.sourceId(),
                    window.arrangement(), window.normalBounds()));
        }
        frames = List.copyOf(next);
        host.presentWindows(new TaskRepository.Snapshot(tasks, true, ""));
        DesktopAutomationEventJournal.record("desktop", "windows", true, "display=" + output.id);
        host.setTaskbarPolicyVisible(active == null || !active.fullscreen());
    }

    ComposedWindow find(TaskRepository.TaskEntry task) {
        if (task != null) for (var window : stack)
            if (window.task == task.taskId && window.grant.app().matchesTask(task)) return window;
        return null;
    }

    void request(TaskRepository.TaskEntry task, ShellTaskCatalog.Action action) {
        var window = find(task);
        if (window == null) throw new IllegalStateException("Window no longer belongs to this desktop");
        switch (action) {
            case ACTIVATE -> activate(window);
            case CLOSE -> remove(window, null);
            case MINIMIZE -> { if (!window.minimized) minimize(window); }
            case UNMINIMIZE -> { if (window.minimized) activate(window); }
            case MAXIMIZE -> window.apply(DesktopWindowAction.MAXIMIZE);
            case FULLSCREEN -> window.apply(DesktopWindowAction.FULLSCREEN);
            case UNMAXIMIZE -> {
                if (window.arrangement() == DesktopWindowAction.MAXIMIZE) window.windowed(null);
            }
            case UNFULLSCREEN -> { if (window.fullscreen()) window.windowed(null); }
        }
    }

    void apply(TaskRepository.TaskEntry task, DesktopWindowAction action) {
        var window = find(task);
        if (window != null) window.apply(action);
    }

    void focus(TaskRepository.TaskEntry task, boolean toggle) {
        var window = find(task);
        if (window == null) return;
        if (toggle && window == active) minimize(window);
        else activate(window);
    }

    void back(TaskRepository.TaskEntry task) {
        focus(task, false);
        if (find(task) != null) back();
    }

    void back() {
        if (active == null) { requestClose(); return; }
        if (active.fullscreen()) { active.apply(DesktopWindowAction.RESTORE); return; }
        active.projection.key(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
        active.projection.key(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
    }

    void requestClose() { requestClose(host::showDesktopDialog); }

    void requestClose(DesktopDialogPresenter presenter) {
        if (stack.isEmpty()) { host.finishAndRemoveTask(); return; }
        presenter.show(owner -> UiDialogs.builder(owner).setTitle(R.string.action_close_desktop)
                .setMessage(R.string.workspace_confirm_close)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, i) -> {
                    if (!closed) host.finishAndRemoveTask();
                }).create());
    }

    HostedKeyboardShortcuts.Target keyboardShortcuts() {
        final int generation = inputGeneration;
        return new HostedKeyboardShortcuts.Target() {
            private final java.util.Set<Integer> held = new java.util.HashSet<>();

            @Override public boolean key(KeyEvent event) {
                if (closed || generation != inputGeneration || !host.acceptsWorkspaceKeys()) return false;
                if (event.getAction() == KeyEvent.ACTION_DOWN) held.add(event.getKeyCode());
                else held.remove(event.getKeyCode());
                return host.dispatchKeyEvent(event);
            }

            @Override public void release() {
                if (!held.isEmpty() && !closed && generation == inputGeneration) releaseInput();
            }
        };
    }

    void releaseInput() {
        inputGeneration++;
        shortcuts.reset();
        if (host.selectingTask()) host.cancelAltTabFromRuntime();
        if (active != null) active.projection.releaseInput();
    }

    boolean key(KeyEvent event) {
        int key = event.getKeyCode();
        if (VolumeKeyAction.accepts(key) || key == KeyEvent.KEYCODE_BACK) return false;
        var result = shortcuts.accept(key, event.getAction() == KeyEvent.ACTION_DOWN, event.getRepeatCount(),
                event.isCtrlPressed(), event.isAltPressed(), event.isShiftPressed(), event.isMetaPressed());
        var action = DesktopShortcutActions.windowAction(result.action);
        if (action != null && active != null) active.apply(action);
        else switch (result.action) {
            case SHOW_DESKTOP -> showDesktop();
            case BACK -> back();
            case SETTINGS -> host.openSettings();
            case SHORTCUT_HELP -> host.toggleShortcutHelp();
            case SYSTEM -> host.toggleSystemPanel();
            case SCREENSHOT -> host.captureDesktopScreenshot();
            case SCREEN_RECORDING -> host.toggleDesktopRecording();
            case NOTIFICATIONS -> host.notifications().toggle();
            case LOCK, TOGGLE_LAYOUT, DISPLAY_FORWARD, DISPLAY_REVERSE, DISPLAY_COMMIT, DISPLAY_CANCEL ->
                    DesktopShortcutActions.dispatch(result.action);
            case ALT_TAB_FORWARD, ALT_TAB_REVERSE -> {
                // Alt down reached the source. Its release belongs to the switcher, even on cancellation.
                if (!host.selectingTask() && active != null) active.projection.releaseInput();
                host.advanceAltTab(result.action == KeyboardShortcutStateMachine.Action.ALT_TAB_REVERSE);
            }
            case ALT_TAB_COMMIT -> { host.finishAltTab(); return true; }
            default -> { }
        }
        if (result.consumed) return true;
        if (host.selectingTask()) return key != KeyEvent.KEYCODE_ESCAPE;
        if (active == null) return false;
        active.projection.key(event);
        return true;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        AppearanceStore.unlisten(appearanceChanged);
        frames = List.of();
        for (var window : List.copyOf(stack)) remove(window, null);
        worker.getLooper().quitSafely();
    }
}
