package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.PopupMenu;
import android.widget.Toast;

/** A Start-local destination choice, not an input or Desktop session selection. */
final class StartDisplaySelector {
    record Target(int displayId, String uniqueId, String placement) {
        Target(int displayId, String uniqueId) { this(displayId, uniqueId, "auto"); }
    }

    private final Activity mActivity;
    private final Button mButton;
    private final Runnable mChanged;
    private Target mSelected;
    private String mSelectedLabel;
    private PopupMenu mMenu;
    private int mGeneration;

    StartDisplaySelector(Activity activity, DesktopUiFactory ui, Runnable changed) {
        mActivity = activity;
        mChanged = changed;
        if (activity instanceof StartActivity && activity.getIntent().hasExtra("start.display_id")) {
            final int id = activity.getIntent().getIntExtra("start.display_id", -1);
            if (id >= 0) {
                mSelected = new Target(id, activity.getIntent().getStringExtra("start.display_unique_id"));
                mSelectedLabel = activity.getIntent().getStringExtra("start.display_name") + " [" + id + "]";
            }
        }
        mButton = ui.actionButton(R.string.start_current_display, UiColor.SURFACE);
        mButton.setTextSize(13);
        mButton.setSingleLine(true);
        mButton.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        mButton.setMinWidth(0);
        mButton.setMinimumWidth(0);
        mButton.setPadding(ui.dp(8), 0, ui.dp(8), 0);
        final var icon = activity.getDrawable(R.drawable.ic_arrow_down);
        if (icon != null) {
            UiAppearance.compound(mButton, UiColor.TEXT);
            icon.setBounds(0, 0, ui.dp(16), ui.dp(16));
            mButton.setCompoundDrawablesRelative(null, null, icon, null);
            mButton.setCompoundDrawablePadding(ui.dp(4));
        }
        updateLabel();
        mButton.setOnClickListener(view -> show());
    }

    Button view() { return mButton; }

    boolean selectsCurrentDisplay() {
        return mSelected == null;
    }

    String label() {
        return mSelected == null ? mActivity.getString(R.string.start_current_display) : mSelectedLabel;
    }

    Target target() {
        return mSelected == null
                ? new Target(mActivity.getDisplay().getDisplayId(), null)
                : mSelected;
    }

    void dismiss() {
        ++mGeneration;
        if (mMenu != null) { mMenu.dismiss(); mMenu = null; }
    }

    private void show() {
        showMenu(mButton, null);
    }

    /**
     * Shows the destination choices anchored at {@code anchor}; {@code extra} adds further
     * groups after the displays (the compact Desktop control adds launch modes).
     */
    void showMenu(final android.view.View anchor, final java.util.function.Consumer<android.view.Menu> extra) {
        dismiss();
        final int generation = mGeneration;
        TaskCommandQueue.execute(() -> {
            try {
                final DesktopDisplayInfo[] displays = DesktopDisplayCatalog.read();
                mActivity.runOnUiThread(() -> {
                    if (generation != mGeneration || !anchor.isAttachedToWindow()
                            || !anchor.isShown() || mActivity.isFinishing()
                            || mActivity.isDestroyed()) { return; }
                    final PopupMenu menu = new PopupMenu(mActivity, anchor, Gravity.END);
                    mMenu = menu;
                    if (extra != null) {
                        // A platform menu rejects orders outside 0..0xffff. Equal orders keep their
                        // insertion order, so the heading stays above the current-display choice.
                        menu.getMenu().add(1, -1, 0, R.string.display_selector).setEnabled(false);
                    }
                    menu.getMenu().add(0, 0, 0, R.string.start_current_display)
                            .setCheckable(true).setChecked(mSelected == null)
                            .setOnMenuItemClickListener(item -> { select(null); return true; });
                    int index = 1;
                    for (final DesktopDisplayInfo display : displays) {
                        menu.getMenu().add(0, index, index++, displayLabel(display))
                                .setCheckable(true)
                                .setChecked(mSelected != null && mSelected.displayId() == display.id
                                        && java.util.Objects.equals(mSelected.uniqueId(), display.uniqueId))
                                .setOnMenuItemClickListener(item -> { select(display); return true; });
                    }
                    menu.getMenu().setGroupCheckable(0, true, true);
                    if (extra != null) extra.accept(menu.getMenu());
                    menu.show();
                });
            } catch (java.io.IOException | RuntimeException error) {
                mActivity.runOnUiThread(() -> {
                    if (generation == mGeneration && anchor.isShown()) {
                        Toast.makeText(mActivity, ShellAccess.usefulMessage(error), Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private void select(DesktopDisplayInfo display) {
        mSelected = display == null ? null : new Target(display.id, display.uniqueId);
        mSelectedLabel = display == null ? null : displayLabel(display);
        updateLabel();
        mChanged.run();
    }

    private void updateLabel() {
        final String label = mSelected == null
                ? mActivity.getString(R.string.start_current_display) : mSelectedLabel;
        mButton.setText(label);
        final String description = mActivity.getString(R.string.start_launch_display, label);
        mButton.setContentDescription(description);
        mButton.setTooltipText(description);
    }

    private static String displayLabel(DesktopDisplayInfo display) {
        return display.name + " [" + display.id + "]";
    }
}
