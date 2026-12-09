package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.UiColor.ACCENT;
import static io.github.mekhontsev.magicdesk.UiColor.PANEL;
import static io.github.mekhontsev.magicdesk.UiColor.SURFACE;
import static io.github.mekhontsev.magicdesk.UiColor.TEXT;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class ShortcutHelpController {
    private final Context mContext;
    private final DesktopUiFactory mUi;
    private final Runnable mHidePanels;
    private final Runnable mPanelUnavailable;

    private LinearLayout mPanel;

    ShortcutHelpController(
            final Context context,
            final DesktopUiFactory ui,
            final Runnable hidePanels,
            final Runnable panelUnavailable) {
        mContext = context;
        mUi = ui;
        mHidePanels = hidePanels;
        mPanelUnavailable = panelUnavailable;
    }

    LinearLayout createPanel() {
        final LinearLayout panel = new LinearLayout(mContext);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(16), dp(18), dp(16));
        panel.setBackground(mUi.popupSurface());
        panel.setVisibility(View.GONE);
        panel.setClickable(true);

        final LinearLayout header = new LinearLayout(mContext);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(mContext);
        title.setText(R.string.shortcuts_title);
        UiAppearance.text(title, TEXT);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        final Button close =
                mUi.smallButton(R.string.action_close, SURFACE);
        close.setOnClickListener(view -> mHidePanels.run());
        header.addView(close, new LinearLayout.LayoutParams(
                dp(86), LinearLayout.LayoutParams.WRAP_CONTENT));
        panel.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        final LinearLayout shortcuts = createList(mContext, mUi);

        final ScrollView scroll = new ScrollView(mContext);
        scroll.addView(shortcuts, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        mPanel = panel;
        return panel;
    }

    void toggle(
            final DesktopPanelWindowController panels,
            final Rect contentBounds) {
        if (panels == null || mPanel == null) {
            return;
        }
        if (panels.isRequested(mPanel)) {
            panels.hide(mPanel);
            return;
        }
        final int areaWidth = contentBounds.width();
        final int areaHeight = contentBounds.height();
        final int width = Math.max(1, Math.min(dp(520), areaWidth - dp(24)));
        final int height =
                Math.max(1, Math.min(dp(560), areaHeight - dp(24)));
        if (!panels.show(
                mPanel, ShellPanelPlacement.centered(width, height),
                false, "MagicDesk keyboard shortcuts")) {
            mPanelUnavailable.run();
        }
    }

    /** The shortcut list, shared by the Desktop overlay and the Settings application. */
    static LinearLayout createList(final Context context, final DesktopUiFactory ui) {
        final LinearLayout shortcuts = new LinearLayout(context);
        shortcuts.setOrientation(LinearLayout.VERTICAL);
        for (final ShortcutCatalog.Entry entry : ShortcutCatalog.ENTRIES) {
            addRow(context, ui, shortcuts, entry.keysResId, entry.actionResId);
        }
        return shortcuts;
    }

    private static void addRow(
            final Context context,
            final DesktopUiFactory ui,
            final LinearLayout panel,
            final int keysResId,
            final int actionResId) {
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, ui.dp(7), 0, ui.dp(7));
        final TextView keys = new TextView(context);
        keys.setText(keysResId);
        UiAppearance.text(keys, ACCENT);
        keys.setTextSize(14);
        keys.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        row.addView(keys, new LinearLayout.LayoutParams(
                ui.dp(150), LinearLayout.LayoutParams.WRAP_CONTENT));
        final TextView action = new TextView(context);
        action.setText(actionResId);
        UiAppearance.text(action, TEXT);
        action.setTextSize(14);
        row.addView(action, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        panel.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private int dp(final int value) {
        return mUi.dp(value);
    }
}
