package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.graphics.Rect;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Local frame, not an Android freeform task. The surface never owns the application's lifetime. */
final class ComposedWindow extends FrameLayout {
    final ComposedWorkspace workspace;
    final AndroidWindowTarget grant;
    final WorkspaceProjection projection;
    private final DesktopUiFactory ui;
    private final LinearLayout bar;
    private final ImageButton maximize;
    private final int barHeight;
    private float radius;
    private RelativeWindowBounds normal;
    private WorkspaceGeometry.Box bounds;
    private DesktopWindowAction arrangement;
    DesktopWindowAction arrangement() { return arrangement; }
    private boolean active;
    boolean minimized;
    int task = -1;
    private DesktopActivityLaunchResult.Completion pending;
    private final Runnable deadline = () -> fail(new java.io.IOException("No application task on the window display"));

    @SuppressLint("ClickableViewAccessibility")
    ComposedWindow(ComposedWorkspace workspace, AndroidWindowTarget grant, DesktopLaunchPresentation presentation,
            DesktopActivityLaunchResult.Completion pending) {
        super(workspace.host);
        this.workspace = workspace;
        this.grant = grant;
        this.pending = pending;
        ui = workspace.ui;
        normal = presentation.bounds;
        barHeight = ui.dp(36);
        arrangement = presentation.mode == DesktopLaunchMode.FULLSCREEN ? DesktopWindowAction.FULLSCREEN : null;
        projection = new WorkspaceProjection(getContext(), workspace.worker, workspace.output, grant,
                this::started, this::fail);
        projection.view.setOnTouchListener((v, event) -> projection.motion(event));
        addView(projection.view, new LayoutParams(-1, -1));
        bar = new LinearLayout(getContext());
        bar.setGravity(Gravity.CENTER_VERTICAL);
        addView(bar, new LayoutParams(-1, barHeight));
        var menu = new ImageButton(getContext());
        menu.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        menu.setBackground(UiAppearance.feedback(getContext(), ui.dp(6)));
        int inset = ui.dp(7);
        menu.setPadding(inset, inset, inset, inset);
        menu.setContentDescription(getContext().getString(R.string.action_arrange_window));
        menu.setTooltipText(menu.getContentDescription());
        menu.setOnClickListener(v -> arrange());
        bar.addView(menu, new LinearLayout.LayoutParams(barHeight, -1));
        UiAppearance.icon(menu, R.drawable.ic_snap_left, UiColor.TEXT);
        if (grant.app().icon != null) menu.setImageDrawable(grant.app().icon);
        else workspace.worker.post(() -> {
            try {
                var icon = getContext().getPackageManager().getActivityIcon(grant.component());
                workspace.main.post(() -> menu.setImageDrawable(icon));
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
                // Keep the arrangement symbol for an unavailable launcher icon.
            }
        });
        var title = new TextView(getContext());
        title.setText(grant.app().label);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTextSize(13);
        title.setGravity(Gravity.CENTER_VERTICAL);
        UiAppearance.text(title, UiColor.TEXT);
        var arrow = UiAppearance.symbol(getContext(), R.drawable.ic_arrow_down, UiColor.TEXT);
        arrow.setBounds(0, 0, ui.dp(16), ui.dp(16));
        title.setCompoundDrawablesRelative(null, null, arrow, null);
        title.setCompoundDrawablePadding(ui.dp(4));
        // Keep the chevron next to the label, but let the entire caption handle dragging.
        var caption = new FrameLayout(getContext());
        caption.addView(title, new LayoutParams(LayoutParams.WRAP_CONTENT, -1));
        caption.setOnTouchListener(new Drag(0));
        caption.setOnClickListener(v -> arrange());
        bar.addView(caption, new LinearLayout.LayoutParams(0, -1, 1));
        button(R.drawable.ic_remove, R.string.window_minimize, () -> workspace.minimize(this));
        maximize = button(R.drawable.ic_window_maximize, R.string.window_maximize,
                () -> apply(arrangement == null ? DesktopWindowAction.MAXIMIZE : DesktopWindowAction.RESTORE));
        button(R.drawable.ic_close, R.string.action_close_window, () -> workspace.remove(this, null));
        setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline outline) {
                // The resize gutter is a hit target, not part of the visible frame.
                int inset = view.getPaddingLeft();
                outline.setRoundRect(inset, inset, view.getWidth() - inset, view.getHeight() - inset, radius);
            }
        });
        UiAppearance.background(this, UiColor.SURFACE);
        setClipToOutline(true);
        setElevation(ui.dp(4));
        setClickable(true);
        // EVENT_WAIT: an observed application on this private display, otherwise release the whole launch.
        workspace.main.postDelayed(deadline, 20_000);
    }

    private ImageButton button(int icon, int description, Runnable click) {
        var control = ui.taskbarIconButton(icon, description, true);
        int inset = ui.dp(8);
        control.setPadding(inset, inset, inset, inset);
        control.setOnClickListener(v -> click.run());
        bar.addView(control, new LinearLayout.LayoutParams(ui.dp(40), -1));
        return control;
    }

    private void started(int id) {
        if (id < 0 || task >= 0) return;
        workspace.main.removeCallbacks(deadline);
        task = id;
        workspace.publish();
        complete(DesktopActivityLaunchResult.observedTask(id, workspace.output.id, grant.task() != null));
    }

    private void complete(DesktopActivityLaunchResult result) {
        var callback = pending;
        pending = null;
        if (callback != null) callback.onComplete(result);
    }

    private void fail(Throwable error) { workspace.remove(this, error); }

    void release(Throwable error) {
        workspace.main.removeCallbacks(deadline);
        projection.close();
        if (pending != null) complete(error == null ? DesktopActivityLaunchResult.failed("Window closed")
                : DesktopActivityLaunchResult.failed(error));
        else if (error != null) workspace.report(error);
    }

    boolean fullscreen() { return arrangement == DesktopWindowAction.FULLSCREEN; }

    void active(boolean value) {
        if (active && !value) projection.releaseInput();
        active = value;
        UiAppearance.background(bar, value ? UiColor.PANEL : UiColor.SURFACE);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) workspace.activate(this);
        return super.dispatchTouchEvent(event);
    }

    private void arrange() {
        workspace.host.showDesktopDialog(owner -> {
            var grid = WindowArrangement.grid(owner, ui, action -> {
                workspace.host.hideTopPanel();
                apply(action);
            }, (button, label) -> {});
            return UiDialogs.builder(owner).setTitle(R.string.action_arrange_window)
                    .setView(grid)
                    .setPositiveButton(R.string.action_open_fullscreen, (d, i) -> apply(DesktopWindowAction.FULLSCREEN))
                    .setNegativeButton(android.R.string.cancel, null).create();
        });
    }

    void apply(DesktopWindowAction action) {
        if (action == DesktopWindowAction.CLOSE) { workspace.remove(this, null); return; }
        if (action == DesktopWindowAction.RESTORE && arrangement == null) { workspace.minimize(this); return; }
        arrangement = action == DesktopWindowAction.RESTORE || action == DesktopWindowAction.UNMAXIMIZE ? null : action;
        if (!fullscreen()) {
            UiAppearance.icon(maximize, arrangement == null ? R.drawable.ic_window_maximize
                    : R.drawable.ic_file_copy, UiColor.TEXT);
            maximize.setContentDescription(getContext().getString(arrangement == null
                    ? R.string.window_maximize : R.string.action_restore_window));
            maximize.setTooltipText(maximize.getContentDescription());
        }
        workspace.activate(this);
        place();
        workspace.publish();
    }

    RelativeWindowBounds normalBounds() { return normal; }

    void windowed(RelativeWindowBounds placement) {
        if (placement != null) normal = placement;
        apply(DesktopWindowAction.UNMAXIMIZE);
    }

    void place() {
        var area = new Rect(0, 0, workspace.area.width(), workspace.area.height());
        if (area.isEmpty()) return;
        var geometry = workspace.geometry();
        if (normal == null) {
            var initial = geometry.initial(workspace.offset(this));
            remember(initial);
        }
        var snap = WindowArrangement.forAction(arrangement);
        var target = snap != null ? NativeWindowBoundsController.snappedBounds(area, snap.left, snap.row)
                : arrangement == null ? normal.resolve(area) : area;
        var frame = new WorkspaceGeometry.Box(target.left, target.top, target.width(), target.height());
        boolean full = fullscreen();
        frame = full ? new WorkspaceGeometry.Box(0, 0, workspace.viewport.width(), workspace.viewport.height())
                : geometry.fit(frame);
        bar.setVisibility(full ? GONE : VISIBLE);
        var shape = workspace.shape;
        radius = arrangement == null ? ui.dp(8) * shape.radiusScale() : 0;
        int edge = arrangement == null ? Math.round(shape.borderDp() * getResources().getDisplayMetrics().density) : 0;
        int top = full ? 0 : barHeight;
        setPadding(edge, edge, edge, edge);
        invalidateOutline();
        var content = (LayoutParams) projection.view.getLayoutParams();
        if (content.topMargin != top) {
            content.topMargin = top;
            projection.view.setLayoutParams(content);
        }
        frame(frame);
        projection.configure(frame.width() - 2 * edge, frame.height() - top - 2 * edge,
                getResources().getDisplayMetrics().densityDpi);
    }

    private void remember(WorkspaceGeometry.Box box) {
        normal = RelativeWindowBounds.from(rect(box), new Rect(0, 0, workspace.area.width(), workspace.area.height()));
    }

    private static Rect rect(WorkspaceGeometry.Box box) {
        return new Rect(box.left(), box.top(), box.left() + box.width(), box.top() + box.height());
    }

    private void frame(WorkspaceGeometry.Box box) {
        Rect origin = fullscreen() ? workspace.viewport : workspace.area;
        setTranslationX(origin.left + box.left());
        setTranslationY(origin.top + box.top());
        if (bounds == null || bounds.width() != box.width() || bounds.height() != box.height())
            setLayoutParams(new LayoutParams(box.width(), box.height(), Gravity.TOP | Gravity.LEFT));
        bounds = box;
    }

    TaskRepository.TaskEntry entry() {
        var app = grant.app();
        String component = grant.component().flattenToString();
        // Keep Android's task identity. The shell consumes geometry and focus on the output.
        Rect placement = rect(bounds);
        Rect origin = fullscreen() ? workspace.viewport : workspace.area;
        placement.offset(origin.left, origin.top);
        return new TaskRepository.TaskEntry(task, task, workspace.output.id, app.packageName, component,
                component, fullscreen() ? "fullscreen" : "freeform", placement, 1,
                getResources().getDisplayMetrics().densityDpi, false, !minimized, active, app.profile.userId);
    }

    Rect clientBounds(Rect placement) {
        var client = new Rect(placement);
        client.inset(getPaddingLeft(), getPaddingTop());
        client.top += ((LayoutParams) projection.view.getLayoutParams()).topMargin;
        return client;
    }

    int edges(int x, int y, int reach) {
        return arrangement != null ? 0 : WorkspaceGeometry.edges(x, y, getWidth(), getHeight(), getPaddingLeft(), reach);
    }

    final class Drag implements OnTouchListener {
        private final int edges;
        private WorkspaceGeometry.Box start;
        private float x, y;
        Drag(int edges) { this.edges = edges; }
        ComposedWindow owner() { return ComposedWindow.this; }

        @Override public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> { start = bounds; x = event.getRawX(); y = event.getRawY(); }
                case MotionEvent.ACTION_MOVE -> {
                    if (start == null || arrangement != null) break;
                    int dx = Math.round(event.getRawX() - x), dy = Math.round(event.getRawY() - y);
                    var geometry = workspace.geometry();
                    frame(edges != 0 ? geometry.resize(start, edges, dx, dy)
                            : geometry.fit(start.move(start.left() + dx, start.top() + dy)));
                }
                case MotionEvent.ACTION_UP -> {
                    if (bounds.equals(start)) {
                        if (edges == 0) view.performClick();
                    }
                    else {
                        remember(bounds);
                        place();
                        workspace.publish();
                    }
                    start = null;
                }
                case MotionEvent.ACTION_CANCEL -> { start = null; place(); }
            }
            return true;
        }
    }
}
