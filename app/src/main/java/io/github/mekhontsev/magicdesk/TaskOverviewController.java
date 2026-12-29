package io.github.mekhontsev.magicdesk;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class TaskOverviewController {
    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private static final int PREVIEW_WIDTH_DP = 200;
    private static final int PREVIEW_HEIGHT_DP = 120;

    private LinearLayout mPanel;
    private int mLoadGeneration;
    private int mContentGeneration;
    private TaskPreviewSession<Bitmap> mPreviews = new TaskPreviewSession<>();
    // Preview slots of the tiles currently shown; a repopulated tile replaces its slot.
    private final Map<Integer, PreviewSlot> mPreviewSlots = new LinkedHashMap<>();

    TaskOverviewController(
            final DesktopShellActivity activity,
            final DesktopUiFactory ui) {
        mActivity = activity;
        mUi = ui;
    }

    LinearLayout create() {
        final LinearLayout panel = new LinearLayout(mActivity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(14), dp(14), dp(12));
        panel.setBackground(mUi.rounded(
                UiColor.PANEL,
                dp(8),
                UiColor.ACCENT));
        panel.setVisibility(View.GONE);
        panel.setClickable(true);
        panel.setFocusable(true);
        mPanel = panel;
        mActivity.registerAutomationUiElement(
                panel, "panel.open_tasks", "panel", "Open tasks");
        return panel;
    }

    boolean ownsPanel(final android.view.View panel) {
        return panel != null && panel == mPanel;
    }

    boolean isVisible() {
        final DesktopPanelWindowController panels = mActivity.panels();
        return panels != null && panels.isRequested(mPanel);
    }

    void toggle() {
        mActivity.resetAltTabState();
        if (isVisible()) {
            mActivity.hideAllPanels();
            return;
        }
        show();
    }

    void show() {
        mActivity.resetAltTabState();
        mActivity.captureInteractionStackForPanel();
        mActivity.hideAllPanels();
        final int displayId = mActivity.getCurrentDisplayId();
        final int generation = ++mLoadGeneration;
        mActivity.loadWorkspaceTasks(displayId, snapshot ->
                mActivity.runOnUiThread(() -> {
                    if (generation != mLoadGeneration
                            || mActivity.isActivityUnavailable()
                            || displayId != mActivity.getCurrentDisplayId()) {
                        return;
                    }
                    final TaskRepository.Snapshot desktopSnapshot =
                            mActivity.setTaskSnapshot(snapshot);
                    populate(desktopSnapshot);
                    showPanel();
                }));
    }

    void cancelPendingShow() {
        mLoadGeneration++;
    }

    /** The overview was dismissed: the next presentation captures fresh previews. */
    void onHidden() {
        mPreviews.close();
        mPreviews = new TaskPreviewSession<>();
        mPreviewSlots.clear();
        mContentGeneration++;
        mPanel.removeAllViews();
    }

    void populate(final TaskRepository.Snapshot snapshot) {
        populate(snapshot, true);
    }

    private void populate(
            final TaskRepository.Snapshot snapshot,
            final boolean refreshTerminalProcesses) {
        if (mPanel == null) {
            return;
        }
        final int contentGeneration = ++mContentGeneration;
        mPanel.removeAllViews();
        mPreviewSlots.clear();

        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(mActivity);
        final List<TaskRepository.TaskEntry> tasks = new ArrayList<>();
        for (final TaskRepository.TaskEntry task : snapshot.tasks) {
            if (mActivity.isTaskbarTask(task)) {
                tasks.add(task);
            }
        }
        title.setText(mActivity.getString(
                R.string.open_tasks_title,
                Integer.valueOf(tasks.size())));
        UiAppearance.text(title, UiColor.TEXT);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        final Button showDesktop = mUi.smallButton(
                R.string.action_show_desktop,
                UiColor.SURFACE);
        showDesktop.setOnClickListener(view ->
                mActivity.toggleDesktopWorkspace());
        mActivity.registerAutomationUiElement(
                showDesktop, "open_tasks.show_desktop", "button",
                showDesktop.getText());
        header.addView(showDesktop, new LinearLayout.LayoutParams(
                dp(120), LinearLayout.LayoutParams.WRAP_CONTENT));

        final Button close = mUi.smallButton(
                R.string.action_close,
                UiColor.SURFACE);
        close.setOnClickListener(view -> mActivity.hideAllPanels());
        mActivity.registerAutomationUiElement(
                close, "open_tasks.close", "button", close.getText());
        final LinearLayout.LayoutParams closeParams =
                new LinearLayout.LayoutParams(
                        dp(82), LinearLayout.LayoutParams.WRAP_CONTENT);
        closeParams.setMargins(dp(8), 0, 0, 0);
        header.addView(close, closeParams);
        mPanel.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        if (tasks.isEmpty()) {
            final TextView empty = new TextView(mActivity);
            empty.setText(R.string.open_tasks_empty);
            UiAppearance.text(empty, UiColor.MUTED);
            empty.setTextSize(14);
            empty.setGravity(Gravity.CENTER);
            mPanel.addView(empty, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
            return;
        }

        final ScrollView scroll = new ScrollView(mActivity);
        scroll.setFillViewport(true);
        final GridLayout grid = new GridLayout(mActivity);
        final int columns =
                mActivity.getResources().getConfiguration().screenWidthDp >= 900
                        ? 4 : 3;
        grid.setColumnCount(columns);
        for (final TaskRepository.TaskEntry task : tasks) {
            final AppItem app = mActivity.findOrLoadApp(
                    mActivity.getLauncherApps(), task);
            if (app == null) {
                continue;
            }
            grid.addView(
                    createTaskTile(
                            app,
                            task,
                            mActivity.isAltTabTaskSelected(task)),
                    createTileParams());
        }
        scroll.addView(grid, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        final LinearLayout.LayoutParams scrollParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        scrollParams.setMargins(0, dp(12), 0, 0);
        mPanel.addView(scroll, scrollParams);
        if (isVisible()) requestPreviews();
        if (refreshTerminalProcesses) {
            final List<Integer> taskIds = new ArrayList<>();
            for (final TaskRepository.TaskEntry task : tasks) {
                if (TaskTitle.localWindow(mActivity, task)) taskIds.add(task.taskId);
            }
            if (taskIds.isEmpty()) return;
            ConsoleTerminalRegistry.refreshForegroundProcesses(
                    taskIds,
                    changed -> {
                        if (changed
                                && contentGeneration == mContentGeneration
                                && isVisible()
                                && !mActivity.isActivityUnavailable()) {
                            populate(snapshot, false);
                        }
                    });
        }
    }

    boolean showPanel() {
        return showPanel(true);
    }

    boolean showAltTabPanel() {
        // Alt+Tab is driven by the desktop shortcut filter. Keeping its panel
        // non-focusable avoids activating the desktop host behind a fullscreen
        // application while still allowing the normal mouse-driven overview
        // to remain interactive.
        return showPanel(false);
    }

    private boolean showPanel(final boolean focusable) {
        final Rect area = mActivity.getDesktopPanelAreaBounds();
        final int areaWidth = area.width();
        final int areaHeight = area.height();
        final int width = Math.max(1, Math.min(dp(760), areaWidth - dp(32)));
        final int height = Math.max(1, Math.min(
                dp(520),
                areaHeight - dp(32)));
        final DesktopPanelWindowController panels = mActivity.panels();
        if (panels != null && panels.show(
                mPanel,
                ShellPanelPlacement.centered(width, height),
                focusable,
                "MagicDesk open tasks")) {
            requestPreviews();
            return true;
        }
        mActivity.setErrorStatus(
                "PANEL-001",
                mActivity.getString(R.string.status_desktop_panel_unavailable));
        return false;
    }

    /**
     * Captures each shown window once per presentation. Without the privileged service there is
     * no task capture, and tiles keep their application icons.
     */
    private void requestPreviews() {
        if (!ShellAccess.isReady()) {
            return;
        }
        final TaskPreviewSession<Bitmap> session = mPreviews;
        TaskThumbnails.load(session, session.claim(mPreviewSlots.keySet()),
                dp(PREVIEW_WIDTH_DP), dp(PREVIEW_HEIGHT_DP),
                (taskId, preview) -> mActivity.runOnUiThread(() -> {
                    if (mActivity.isActivityUnavailable() || !session.publish(taskId, preview)) {
                        preview.recycle();
                        return;
                    }
                    final PreviewSlot slot = mPreviewSlots.get(Integer.valueOf(taskId));
                    if (slot != null) {
                        slot.show(preview);
                    }
                }));
    }

    private View createTaskTile(
            final AppItem app,
            final TaskRepository.TaskEntry task,
            final boolean selected) {
        final LinearLayout tile = new LinearLayout(mActivity);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(dp(6), dp(4), dp(6), dp(6));
        tile.setBackground(mUi.rounded(
                UiColor.SURFACE,
                dp(6),
                selected
                        ? UiColor.ATTENTION
                        : (task.active
                                ? UiColor.ACCENT
                                : UiColor.SURFACE)));
        tile.setClickable(true);
        tile.setFocusable(true);
        tile.setOnClickListener(view -> {
            mActivity.resetAltTabState();
            mActivity.hideAllPanels();
            mActivity.focusTask(app, task);
        });
        final String taskLabel = TaskTitle.resolve(mActivity, app, task);
        mActivity.registerContextTarget(tile, app, task);
        mActivity.registerAutomationUiElement(
                tile,
                "open_tasks.task." + task.taskId,
                "application",
                taskLabel,
                app.packageName,
                task.taskId);

        // Title bar: application icon, window title and close, as above a window.
        final LinearLayout header = new LinearLayout(mActivity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final ImageView icon = new ImageView(mActivity);
        UiApplicationIcon.bind(icon, app, UiColor.TEXT);
        final LinearLayout.LayoutParams iconParams =
                new LinearLayout.LayoutParams(dp(18), dp(18));
        iconParams.setMargins(dp(2), 0, dp(6), 0);
        header.addView(icon, iconParams);

        final TextView label = new TextView(mActivity);
        label.setText(taskLabel);
        UiAppearance.text(label, UiColor.TEXT);
        label.setTextSize(12);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(label, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        final ImageButton close = new ImageButton(mActivity);
        close.setImageResource(
                R.drawable.ic_close);
        UiAppearance.image(close, UiColor.MUTED);
        close.setBackgroundColor(Color.TRANSPARENT);
        close.setPadding(dp(5), dp(5), dp(5), dp(5));
        close.setContentDescription(
                mActivity.getString(R.string.action_close_window));
        close.setOnClickListener(view -> mActivity.closeTask(app, task));
        mActivity.registerAutomationUiElement(
                close,
                "open_tasks.task." + task.taskId + ".close",
                "button",
                mActivity.getString(R.string.action_close_window),
                app.packageName,
                task.taskId);
        header.addView(close, new LinearLayout.LayoutParams(dp(28), dp(28)));
        tile.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // The window preview, or its application icon until (or unless) one is captured.
        final FrameLayout previewFrame = new FrameLayout(mActivity);
        previewFrame.setBackground(mUi.rounded(
                UiColor.SURFACE_LOW, dp(4), UiColor.SURFACE_LOW));
        previewFrame.setClipToOutline(true);
        final ImageView placeholder = new ImageView(mActivity);
        UiApplicationIcon.bind(placeholder, app, UiColor.TEXT);
        previewFrame.addView(placeholder, new FrameLayout.LayoutParams(
                dp(42), dp(42), Gravity.CENTER));
        final ImageView preview = new ImageView(mActivity);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setVisibility(View.GONE);
        previewFrame.addView(preview, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        final LinearLayout.LayoutParams previewParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        previewParams.setMargins(0, dp(2), 0, 0);
        tile.addView(previewFrame, previewParams);

        final PreviewSlot slot = new PreviewSlot(placeholder, preview);
        mPreviewSlots.put(Integer.valueOf(task.taskId), slot);
        final Bitmap captured = mPreviews.preview(task.taskId);
        if (captured != null) {
            slot.show(captured);
        }
        return tile;
    }

    private GridLayout.LayoutParams createTileParams() {
        final GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = dp(148);
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        params.setMargins(dp(4), dp(4), dp(4), dp(4));
        return params;
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }

    private static final class PreviewSlot {
        private final ImageView mPlaceholder;
        private final ImageView mPreview;

        PreviewSlot(final ImageView placeholder, final ImageView preview) {
            mPlaceholder = placeholder;
            mPreview = preview;
        }

        void show(final Bitmap bitmap) {
            mPreview.setImageBitmap(bitmap);
            mPreview.setVisibility(View.VISIBLE);
            mPlaceholder.setVisibility(View.GONE);
        }
    }
}
