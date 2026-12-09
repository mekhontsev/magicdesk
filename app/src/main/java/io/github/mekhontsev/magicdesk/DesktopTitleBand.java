package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Title bar of the maximized window on the system status bar strip.
 *
 * <p>Android keeps the status bar shown while freeform windows are visible and keeps freeform
 * windows below it, so a maximized window cannot take the strip. A theme's top panel covers that
 * strip itself; without one, the strip above a maximized window names it, as a top panel does on
 * Linux desktops. While the strip can host window controls, a maximized window drops Android's
 * caption, and the strip carries its Back, minimize, restore and close controls instead. A window
 * that keeps its caption keeps its own controls, which the strip would only repeat.
 *
 * <p>The strip stays the maximized window's title bar while that window is inactive, as a title
 * bar of its own would: a window floating above it, or an open Desktop menu, leaves its title and
 * controls in the inactive color. The theme's window frame places the controls and the title as
 * on a window's own title bar, a centered title in the middle of the strip.
 */
final class DesktopTitleBand implements AutoCloseable {
    /** Width of a strip control, and the space the title keeps from a bare edge, in dp. */
    private static final int BUTTON_DP = 44;
    private static final int TITLE_EDGE_DP = 12;
    private final DesktopShellActivity mActivity;
    private final DesktopTaskbarHost mHost;
    private final DesktopLayoutController mLayout;
    private final ShellTaskCatalog mTasks;
    private final DesktopUiFactory mUi;
    private final FrameLayout mView;
    private final LinearLayout mLabel;
    /** Controls before the title: the window controls at the start, then Back. */
    private final LinearLayout mLeading;
    /** The window controls at the end. */
    private final LinearLayout mTrailing;
    private final ImageView mIcon;
    private final TextView mTitle;
    private final Map<ShellTaskCatalog.Action, Control> mControls =
            new EnumMap<>(ShellTaskCatalog.Action.class);
    private final Runnable mChanged = this::refresh;
    private ShellWindowFrame mStyle;
    private ShellTaskCatalog.Window mWindow;
    private Boolean mHostsControls;
    private boolean mClosed;

    /** A window control with its symbol, published to automation under a stable id. */
    private record Control(ImageButton view, int icon, String automationId, int label) { }

    DesktopTitleBand(DesktopShellActivity activity, DesktopUiFactory ui, DesktopTaskbarHost host,
            DesktopLayoutController layout) {
        mActivity = activity;
        mHost = host;
        mLayout = layout;
        mUi = ui;
        mTasks = activity.shellTasks();
        mView = new FrameLayout(activity);
        mLabel = new LinearLayout(activity);
        mLabel.setOrientation(LinearLayout.HORIZONTAL);
        mLabel.setGravity(Gravity.CENTER_VERTICAL);
        mIcon = new ImageView(activity);
        mIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams icon = new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20));
        icon.setMarginEnd(ui.dp(10));
        mLabel.addView(mIcon, icon);
        mTitle = new TextView(activity);
        mTitle.setTextSize(14);
        mTitle.setSingleLine(true);
        mTitle.setEllipsize(TextUtils.TruncateAt.END);
        mLabel.addView(mTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        mView.addView(mLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mLeading = group(Gravity.START);
        mTrailing = group(Gravity.END);
        control(R.drawable.ic_file_back, R.string.action_back_to_application,
                ShellTaskCatalog.Action.BACK, "title_band.back");
        control(R.drawable.ic_window_minimize, R.string.action_minimize_window,
                ShellTaskCatalog.Action.MINIMIZE, "title_band.minimize");
        control(R.drawable.ic_window_restore, R.string.action_restore_window,
                ShellTaskCatalog.Action.UNMAXIMIZE, "title_band.restore");
        control(R.drawable.ic_close, R.string.action_close_window,
                ShellTaskCatalog.Action.CLOSE, "title_band.close");
        // A title bar restores its maximized window on double click.
        GestureDetector doubleTap = new GestureDetector(activity, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onDoubleTap(MotionEvent event) {
                request(ShellTaskCatalog.Action.UNMAXIMIZE);
                return true;
            }
        });
        mView.setOnTouchListener((view, event) -> doubleTap.onTouchEvent(event));
        mTasks.listen(mChanged);
        layout.shellLayout().listen(mChanged);
        DesktopShortcutService.addAvailabilityListener(mChanged);
        AppearanceStore.listen(mChanged);
        refresh();
    }

    private LinearLayout group(int side) {
        LinearLayout group = new LinearLayout(mActivity);
        group.setOrientation(LinearLayout.HORIZONTAL);
        group.setGravity(Gravity.CENTER_VERTICAL);
        mView.addView(group, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT, side | Gravity.CENTER_VERTICAL));
        return group;
    }

    private void control(int icon, int description, ShellTaskCatalog.Action action,
            String automationId) {
        ImageButton button = mUi.taskbarIconButton(icon, description, false);
        button.setOnClickListener(view -> request(action));
        button.setLayoutParams(new LinearLayout.LayoutParams(mUi.dp(BUTTON_DP), mUi.dp(40)));
        mControls.put(action, new Control(button, icon, automationId, description));
    }

    /**
     * Places the controls and the title as the theme's window frame does: the controls on its
     * side, close outermost, Back just before the title, and the title at its alignment, after the
     * icon only at the start.
     */
    private void arrange(ShellWindowFrame style) {
        if (style.equals(mStyle)) return;
        mStyle = style;
        boolean atStart = style.controls() == ShellWindowFrame.Side.START;
        mLeading.removeAllViews();
        mTrailing.removeAllViews();
        if (atStart) add(mLeading, ShellTaskCatalog.Action.CLOSE, ShellTaskCatalog.Action.MINIMIZE,
                ShellTaskCatalog.Action.UNMAXIMIZE);
        add(mLeading, ShellTaskCatalog.Action.BACK);
        if (!atStart) add(mTrailing, ShellTaskCatalog.Action.MINIMIZE, ShellTaskCatalog.Action.UNMAXIMIZE,
                ShellTaskCatalog.Action.CLOSE);
        mIcon.setVisibility(style.title() == ShellAppearance.Alignment.START ? View.VISIBLE : View.GONE);
        mTitle.setGravity(Gravity.CENTER_VERTICAL | switch (style.title()) {
            case START -> Gravity.START;
            case CENTER -> Gravity.CENTER_HORIZONTAL;
            case END -> Gravity.END;
        });
    }

    private void add(LinearLayout group, ShellTaskCatalog.Action... actions) {
        for (ShellTaskCatalog.Action action : actions) {
            ImageButton view = mControls.get(action).view();
            group.addView(view, view.getLayoutParams());
        }
    }

    private void request(ShellTaskCatalog.Action action) {
        if (mWindow != null) mTasks.request(mWindow.id(), action);
    }

    /**
     * Whether this strip hosts a maximized window's controls, or null until the Desktop layout
     * can say. It hosts them while the display has a strip, no theme panel covers it, and the
     * overlay that draws it is available.
     */
    Boolean hostsWindowControls() {
        if (mClosed) return null;
        DesktopViewport viewport = mLayout.viewport();
        if (viewport == null || mLayout.paintPanelId() == null) return null;
        return viewport.insetTop() > 0 && !mLayout.shellLayout().hasStatusBand()
                && DesktopShortcutService.isOverlayAvailable();
    }

    /**
     * The window this strip titles, or null when it titles none: the topmost window that fills
     * the work area, active or not, unless a fullscreen window above it covers the strip. Windows
     * floating above it leave it the strip, and minimized windows are passed over. {@code windows}
     * are in stacking order, topmost first.
     */
    static ShellTaskCatalog.Window target(java.util.List<ShellTaskCatalog.Window> windows) {
        for (ShellTaskCatalog.Window window : windows) {
            ShellTaskCatalog.Task task = window.task();
            if (task.minimized()) continue;
            if (task.fullscreen()) return null;
            if (task.maximized()) return window;
        }
        return null;
    }

    private void refresh() {
        if (mClosed) return;
        arrange(AppearanceStore.current(mActivity).windowFrame());
        Boolean hosts = hostsWindowControls();
        if (!Objects.equals(hosts, mHostsControls)) {
            mHostsControls = hosts;
            // Maximized windows follow: they drop or regain Android's caption.
            MagicDeskRuntime.refreshDesktopTasks();
        }
        DesktopViewport viewport = mLayout.viewport();
        ShellTaskCatalog.Window window = mTasks.available() ? target(mTasks.snapshot()) : null;
        if (window == null || !Boolean.TRUE.equals(hosts)) {
            mWindow = null;
            mHost.setStatusStrip(null);
            return;
        }
        mWindow = window;
        ShellTaskCatalog.Task task = window.task();
        boolean controls = task.captionless();
        UiColor content = task.active() ? UiColor.TEXT : UiColor.MUTED;
        for (Control control : mControls.values()) {
            control.view().setVisibility(controls ? View.VISIBLE : View.GONE);
            UiAppearance.icon(control.view(), control.icon(), content);
            UiAppearance.componentContent(control.view(), content);
            // Automation sees which window each control acts on.
            if (controls) {
                mActivity.registerAutomationUiElement(control.view(), control.automationId(), "button",
                        mActivity.getString(control.label()), task.appId(), task.taskId());
            }
        }
        WindowTitleLayout layout = WindowTitleLayout.of(mStyle, controls ? mUi.dp(3 * BUTTON_DP) : 0,
                controls ? mUi.dp(BUTTON_DP) : 0, mUi.dp(TITLE_EDGE_DP));
        mView.setPadding(mUi.dp(4), 0, mUi.dp(4), 0);
        mLabel.setPaddingRelative(layout.paddingStart(), 0, layout.paddingEnd(), 0);
        UiAppearance.text(mTitle, content);
        mTitle.setText(task.title());
        mView.setContentDescription(task.title());
        AppItem app = mActivity.shellTaskApplication(task.taskId());
        if (app != null) UiApplicationIcon.bind(mIcon, app, UiColor.TEXT);
        else mIcon.setImageDrawable(null);
        ShellBounds output = viewport.outputGeometry();
        int inset = viewport.insetTop();
        Rect band = new Rect(output.left(), output.top(), output.right(), output.top() + inset);
        mHost.setStatusStrip(new DesktopTaskbarHost.Panel(mLayout.paintPanelId(), mView, ShellPanel.Edge.TOP,
                band, band, new Rect(output.left(), output.top(), output.right(), output.bottom()), 0, true));
    }

    @Override public void close() {
        if (mClosed) return;
        mClosed = true;
        DesktopShortcutService.removeAvailabilityListener(mChanged);
        AppearanceStore.unlisten(mChanged);
        mLayout.shellLayout().unlisten(mChanged);
        mTasks.unlisten(mChanged);
        mWindow = null;
        mHost.setStatusStrip(null);
    }
}
