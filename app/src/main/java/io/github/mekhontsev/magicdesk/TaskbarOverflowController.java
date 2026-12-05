package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Owns the taskbar overflow button and its display-scoped popup. */
final class TaskbarOverflowController {
    interface Listener {
        void onItemSelected(Entry entry);
    }

    static final class Entry {
        final AppItem app;
        final TaskRepository.TaskEntry task;

        Entry(
                final AppItem app,
                final TaskRepository.TaskEntry task) {
            this.app = app;
            this.task = task;
        }
    }

    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private final Listener mListener;
    private final List<Entry> mItems = new ArrayList<>();
    private final DesktopMenuNavigator mMenuNavigator;

    private ScrollView mPanel;
    private LinearLayout mList;

    TaskbarOverflowController(
            final DesktopShellActivity activity,
            final DesktopUiFactory ui,
            final Listener listener) {
        mActivity = activity;
        mUi = ui;
        mListener = listener;
        mMenuNavigator = new DesktopMenuNavigator(activity::hideTopPanel);
    }

    void setItems(final List<Entry> items) {
        mItems.clear();
        mItems.addAll(items);
        // A task snapshot refreshes the next menu, not the current interaction.
        // Its displayed rows keep their captured entries until dismissal.
        if (mItems.isEmpty()) {
            hide();
        }
    }

    View createButton(ShellPanelMetrics metrics) {
        final int hiddenCount = mItems.size();

        final FrameLayout button = new FrameLayout(mActivity);
        UiAppearance.component(button, ShellControls.Role.PANEL_BUTTON);
        button.setClickable(true);
        button.setFocusable(true);

        final ImageView icon = new ImageView(mActivity);
        icon.setImageResource(R.drawable.ic_more);
        UiAppearance.image(icon, UiColor.TEXT);
        int inset = dp(metrics.iconInset());
        icon.setPadding(inset, inset, inset, inset);
        button.addView(icon, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        final TextView badge = new TextView(mActivity);
        badge.setText(hiddenCount > 99 ? "99+" : Integer.toString(hiddenCount));
        UiAppearance.text(badge, UiColor.TEXT);
        badge.setTextSize(8);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(mUi.rounded(
                UiColor.DANGER,
                dp(8),
                UiColor.DANGER));
        final FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                dp(16),
                Gravity.TOP | Gravity.END);
        badgeParams.setMargins(0, 0, dp(1), 0);
        button.addView(badge, badgeParams);

        final String description = mActivity.getResources().getQuantityString(
                R.plurals.taskbar_hidden_items_description,
                hiddenCount,
                Integer.valueOf(hiddenCount));
        button.setContentDescription(description);
        button.setTooltipText(description);
        button.setOnClickListener(this::toggle);
        mActivity.registerAutomationUiElement(
                button,
                "taskbar.overflow",
                "button",
                description);
        return button;
    }

    private void hide() {
        final DesktopPanelWindowController panels = mActivity.panels();
        if (panels != null && panels.isRequested(mPanel)) {
            panels.hide(mPanel);
        }
    }

    void release() {
        try {
            hide();
        } finally {
            mItems.clear();
            mPanel = null;
            mList = null;
        }
    }

    private void toggle(final View anchor) {
        final DesktopPanelWindowController panels = mActivity.panels();
        if (panels == null || mItems.isEmpty()) {
            return;
        }
        if (panels.isRequested(mPanel)) {
            panels.hide(mPanel);
            return;
        }
        ensurePanel();
        populate();
        mActivity.captureInteractionStackForPanel();

        final Rect workArea = mActivity.getDesktopPanelAreaBounds();
        final int areaWidth = workArea.width();
        final int rowHeight = desktopDp(54, 44);
        final int width = Math.min(
                desktopDp(300, 230),
                Math.max(1, areaWidth - dp(16)));
        final int maxHeight = Math.max(
                rowHeight,
                workArea.height() - dp(16));
        final int height = Math.min(
                maxHeight,
                mItems.size() * rowHeight + dp(12));
        final int[] location = new int[2];
        anchor.getLocationOnScreen(location);
        if (!panels.show(
                mPanel,
                ShellPanelPlacement.aboveRight(new ShellBounds(
                        location[0], location[1], location[0] + anchor.getWidth(),
                        location[1] + anchor.getHeight()), width, height),
                true,
                false,
                "MagicDesk taskbar overflow")) {
            mActivity.setErrorStatus(
                    "PANEL-001",
                    mActivity.getString(
                            R.string.status_desktop_panel_unavailable));
        } else if (panels.requestsKeyboardFor(mPanel)) {
            mMenuNavigator.activate(mPanel);
        }
    }

    private void ensurePanel() {
        if (mPanel != null) {
            return;
        }
        mList = new LinearLayout(mActivity);
        mList.setOrientation(LinearLayout.VERTICAL);
        mList.setPadding(dp(6), dp(6), dp(6), dp(6));
        mPanel = new ScrollView(mActivity);
        mPanel.setFillViewport(true);
        mPanel.setBackground(mUi.rounded(
                UiColor.PANEL,
                desktopDp(8, 6),
                UiColor.ACCENT));
        mPanel.setClickable(true);
        mPanel.addView(mList, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        mActivity.registerAutomationUiElement(
                mPanel,
                "panel.taskbar_overflow",
                "panel",
                "Taskbar overflow");
    }

    private void populate() {
        mList.removeAllViews();
        mMenuNavigator.prepare(null);
        final int rowHeight = desktopDp(54, 44);
        for (final Entry item : mItems) {
            mList.addView(
                    createRow(item),
                    new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            rowHeight));
        }
    }

    private View createRow(final Entry item) {
        final LinearLayout row = new LinearLayout(mActivity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(7), dp(4), dp(7), dp(4));
        row.setBackground(mUi.interactiveRounded(
                UiColor.SURFACE,
                desktopDp(7, 5),
                item.task != null && item.task.active
                        ? UiColor.ATTENTION
                        : UiColor.SURFACE));
        row.setClickable(true);
        row.setFocusable(true);

        final ImageView icon = new ImageView(mActivity);
        UiApplicationIcon.bind(icon, item.app, UiColor.TEXT);
        icon.setPadding(dp(2), dp(2), dp(2), dp(2));
        row.addView(icon, new LinearLayout.LayoutParams(
                desktopDp(38, 30), desktopDp(38, 30)));

        final LinearLayout labels = new LinearLayout(mActivity);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(9), 0, 0, 0);
        final TextView name = new TextView(mActivity);
        name.setText(item.app.label);
        UiAppearance.text(name, UiColor.TEXT);
        name.setTextSize(mActivity.isCompactDesktopPreview() ? 11 : 13);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(name);
        if (item.task != null) {
            final TextView state = new TextView(mActivity);
            state.setText(mActivity.getString(
                    R.string.context_task_status,
                    Integer.valueOf(item.task.taskId),
                    mActivity.getString(item.task.isFreeform()
                            ? R.string.badge_window
                            : R.string.badge_fullscreen)));
            UiAppearance.text(state, UiColor.MUTED);
            state.setTextSize(mActivity.isCompactDesktopPreview() ? 9 : 10);
            state.setSingleLine(true);
            labels.addView(state);
        }
        row.addView(labels, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        row.setOnClickListener(view -> mListener.onItemSelected(item));
        mActivity.registerContextTarget(row, item.app, item.task);
        mActivity.registerAutomationUiElement(
                row,
                item.task == null
                        ? "taskbar_overflow.app."
                                + DesktopAutomationUiRegistry.identitySegment(
                                        item.app.packageName)
                        : "taskbar_overflow.task." + item.task.taskId,
                "application",
                item.app.label,
                item.app.packageName,
                item.task == null ? -1 : item.task.taskId);
        return row;
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }

    private int desktopDp(
            final int normalValue,
            final int compactValue) {
        return mUi.desktopDp(
                normalValue,
                compactValue,
                mActivity.isCompactDesktopPreview());
    }
}
