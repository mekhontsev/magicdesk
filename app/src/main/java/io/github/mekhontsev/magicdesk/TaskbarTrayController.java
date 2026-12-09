package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.github.mekhontsev.magicdesk.UiAppearance.Corner;

/**
 * The tray of the status component: which icons stay in the taskbar and which the user moved to
 * hidden icons, the hidden-icons button and panel, the Control Center button, and each icon's
 * menu. Icons and their panels belong to their owners; this class only places them.
 */
final class TaskbarTrayController {
    /**
     * One tray icon. {@code present} says whether it exists now, such as Bluetooth while on;
     * {@code open} shows its panel beside the given control.
     */
    record Item(String key, View view, boolean hiddenByDefault, Supplier<Boolean> present,
            Supplier<CharSequence> label, Supplier<Drawable> icon, Consumer<View> open,
            Supplier<List<ContextTarget.Entry>> menu) {
        Item {
            java.util.Objects.requireNonNull(key);
            java.util.Objects.requireNonNull(view);
            java.util.Objects.requireNonNull(present);
            java.util.Objects.requireNonNull(label);
            java.util.Objects.requireNonNull(icon);
            java.util.Objects.requireNonNull(open);
            java.util.Objects.requireNonNull(menu);
        }
    }

    /** App-private, like other shell appearance choices; not part of a theme. */
    private static final String PREFERENCES = "shell-tray";
    private static final String HIDDEN = "hidden";
    private static final String SHOWN = "shown";

    private final DesktopShellActivity mActivity;
    private final DesktopUiFactory mUi;
    private final SharedPreferences mPreferences;
    private final Set<String> mHidden;
    private final Set<String> mShown;
    private final Supplier<List<Item>> mItems;
    private final Runnable mChanged;
    private ImageButton mOverflowButton;
    private ImageButton mControlCenterButton;
    private ScrollView mPanel;
    private LinearLayout mList;

    TaskbarTrayController(DesktopShellActivity activity, DesktopUiFactory ui, Supplier<List<Item>> items,
            Runnable changed) {
        mActivity = activity;
        mUi = ui;
        mItems = items;
        mChanged = changed;
        mPreferences = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        mHidden = new HashSet<>(mPreferences.getStringSet(HIDDEN, Set.of()));
        mShown = new HashSet<>(mPreferences.getStringSet(SHOWN, Set.of()));
    }

    /** The user's choice wins over the icon's default. */
    static boolean hidden(String key, boolean byDefault, Set<String> hidden, Set<String> shown) {
        if (hidden.contains(key)) return true;
        if (shown.contains(key)) return false;
        return byDefault;
    }

    boolean hidden(Item item) {
        return hidden(item.key(), item.hiddenByDefault(), mHidden, mShown);
    }

    /** Present icons that live in the hidden-icons panel. */
    List<Item> hiddenItems() {
        final List<Item> result = new ArrayList<>();
        for (Item item : mItems.get()) if (item.present().get() && hidden(item)) result.add(item);
        return result;
    }

    ImageButton createOverflowButton(boolean compact) {
        mOverflowButton = mUi.taskbarIconButton(R.drawable.ic_arrow_up, R.string.tray_show_hidden, compact);
        mOverflowButton.setOnClickListener(view -> toggleHidden());
        mActivity.registerAutomationUiElement(mOverflowButton, "taskbar.tray_overflow", "button",
                mActivity.getString(R.string.tray_show_hidden));
        return mOverflowButton;
    }

    ImageButton createControlCenterButton(boolean compact) {
        mControlCenterButton = mUi.taskbarIconButton(R.drawable.ic_control_center, R.string.control_center_title, compact);
        mControlCenterButton.setOnClickListener(view -> mActivity.toggleSystemPanel());
        mActivity.registerAutomationUiElement(mControlCenterButton, "taskbar.control_center", "button",
                mActivity.getString(R.string.control_center_title));
        return mControlCenterButton;
    }

    /** Points the hidden-icons button toward where its panel opens. */
    void setEdge(ShellPanel.Edge edge) {
        if (mOverflowButton == null) return;
        UiAppearance.icon(mOverflowButton, switch (edge) {
            case TOP -> R.drawable.ic_arrow_down;
            case BOTTOM -> R.drawable.ic_arrow_up;
            case LEFT -> R.drawable.ic_chevron_right;
            case RIGHT -> R.drawable.ic_chevron_left;
        }, UiColor.TEXT);
    }

    boolean overflowVisible() {
        return !hiddenItems().isEmpty();
    }

    /** The icon's own entries, then moving it between the taskbar and hidden icons. */
    ContextTarget.Actions menu(Item item) {
        final List<ContextTarget.Entry> entries = new ArrayList<>(item.menu().get());
        final boolean hidden = hidden(item);
        entries.add(ContextTarget.Entry.SEPARATOR);
        entries.add(new ContextTarget.Entry(mActivity.getString(hidden ? R.string.tray_show_icon : R.string.tray_hide_icon),
                true, () -> setHidden(item, !hidden)));
        return new ContextTarget.Actions(item.label().get().toString(), entries);
    }

    void setHidden(Item item, boolean hidden) {
        mHidden.remove(item.key());
        mShown.remove(item.key());
        (hidden ? mHidden : mShown).add(item.key());
        mPreferences.edit().putStringSet(HIDDEN, new HashSet<>(mHidden))
                .putStringSet(SHOWN, new HashSet<>(mShown)).apply();
        if (isPanelVisible()) {
            if (hiddenItems().isEmpty()) hidePanel();
            else populate();
        }
        mChanged.run();
    }

    /** Refreshes an open hidden-icons panel after icons changed. */
    void refresh() {
        if (!isPanelVisible()) return;
        if (hiddenItems().isEmpty()) hidePanel();
        else show();
    }

    private boolean isPanelVisible() {
        final DesktopPanelWindowController panels = mActivity.panels();
        return panels != null && mPanel != null && panels.isRequested(mPanel);
    }

    private void hidePanel() {
        final DesktopPanelWindowController panels = mActivity.panels();
        if (panels != null && mPanel != null && panels.isRequested(mPanel)) panels.hide(mPanel);
    }

    private void toggleHidden() {
        if (isPanelVisible()) {
            hidePanel();
            return;
        }
        if (hiddenItems().isEmpty()) return;
        mActivity.captureInteractionStackForPanel();
        show();
    }

    private void show() {
        final DesktopPanelWindowController panels = mActivity.panels();
        if (panels == null || mOverflowButton == null) return;
        ensurePanel();
        populate();
        final var area = mActivity.getDesktopPanelAreaBounds();
        final int width = Math.min(dp(260), Math.max(1, area.width() - dp(16)));
        final int maxHeight = Math.max(1, area.height() - dp(16));
        mPanel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
        final int height = Math.min(maxHeight, mPanel.getMeasuredHeight());
        if (!panels.show(mPanel, panels.besideControl(ShellComposition.Kind.STATUS, mOverflowButton, width, height,
                dp(8)), false, mActivity.getString(R.string.tray_hidden_title))) {
            mActivity.setErrorStatus("PANEL-001", mActivity.getString(R.string.status_desktop_panel_unavailable));
        }
    }

    private void ensurePanel() {
        if (mPanel != null) return;
        mList = new LinearLayout(mActivity);
        mList.setOrientation(LinearLayout.VERTICAL);
        mList.setPadding(dp(6), dp(6), dp(6), dp(6));
        mPanel = new ScrollView(mActivity);
        mPanel.setFillViewport(false);
        mPanel.setBackground(mUi.popupSurface());
        mPanel.setClickable(true);
        mPanel.addView(mList, new ScrollView.LayoutParams(-1, -2));
        mActivity.registerAutomationUiElement(mPanel, "panel.tray_hidden", "panel",
                mActivity.getString(R.string.tray_hidden_title));
    }

    private void populate() {
        mList.removeAllViews();
        for (Item item : hiddenItems()) {
            final LinearLayout row = new LinearLayout(mActivity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), dp(4), dp(8), dp(4));
            row.setMinimumHeight(dp(44));
            row.setBackground(mUi.interactiveRounded(UiColor.TRANSPARENT, mUi.corner(Corner.SMALL), UiColor.TRANSPARENT));
            row.setClickable(true);
            row.setFocusable(true);
            final ImageView icon = new ImageView(mActivity);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setImageDrawable(item.icon().get());
            row.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
            final TextView label = new TextView(mActivity);
            final CharSequence text = item.label().get();
            label.setText(text);
            label.setTextSize(13);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setPadding(dp(10), 0, 0, 0);
            UiAppearance.text(label, UiColor.TEXT);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            row.setContentDescription(text);
            row.setTooltipText(text);
            // The panel gives way to the icon's own panel, which opens from the same button.
            row.setOnClickListener(view -> item.open().accept(mOverflowButton));
            mActivity.registerActionsContextTarget(row, () -> menu(item));
            mActivity.registerAutomationUiElement(row, "taskbar.hidden." + item.key(), "button", text.toString());
            mList.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    void release() {
        hidePanel();
        mPanel = null;
        mList = null;
        mOverflowButton = null;
        mControlCenterButton = null;
    }

    private int dp(int value) {
        return mUi.dp(value);
    }
}
