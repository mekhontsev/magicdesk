package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.widget.GridLayout;
import android.widget.ImageButton;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** One order and one geometry for all presenters of the window arrangement menu. */
enum WindowArrangement {
    LEFT(DesktopWindowAction.SNAP_LEFT, true, 0,
            R.drawable.ic_snap_left, R.string.arrange_left),
    RIGHT(DesktopWindowAction.SNAP_RIGHT, false, 0,
            R.drawable.ic_snap_right, R.string.arrange_right),
    TOP_LEFT(DesktopWindowAction.SNAP_TOP_LEFT, true, -1,
            R.drawable.ic_snap_top_left, R.string.arrange_top_left),
    TOP_RIGHT(DesktopWindowAction.SNAP_TOP_RIGHT, false, -1,
            R.drawable.ic_snap_top_right, R.string.arrange_top_right),
    BOTTOM_LEFT(DesktopWindowAction.SNAP_BOTTOM_LEFT, true, 1,
            R.drawable.ic_snap_bottom_left, R.string.arrange_bottom_left),
    BOTTOM_RIGHT(DesktopWindowAction.SNAP_BOTTOM_RIGHT, false, 1,
            R.drawable.ic_snap_bottom_right, R.string.arrange_bottom_right);

    final DesktopWindowAction action;
    final boolean left;
    final int row;
    private final int icon, label;

    WindowArrangement(DesktopWindowAction action, boolean left, int row, int icon, int label) {
        this.action = action;
        this.left = left;
        this.row = row;
        this.icon = icon;
        this.label = label;
    }

    static WindowArrangement forAction(DesktopWindowAction action) {
        for (var option : values()) if (option.action == action) return option;
        return null;
    }

    static GridLayout grid(Context context, DesktopUiFactory ui, Consumer<DesktopWindowAction> select,
            BiConsumer<ImageButton, Integer> register) {
        var grid = new GridLayout(context);
        grid.setColumnCount(2);
        for (var item : values()) {
            var button = ui.menuIconButton(item.icon, item.label);
            button.setTooltipText(context.getString(item.label));
            button.setOnClickListener(view -> select.accept(item.action));
            var params = new GridLayout.LayoutParams();
            params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            params.width = 0;
            params.height = ui.dp(56);
            int gap = ui.dp(2);
            params.setMargins(gap, gap, gap, gap);
            grid.addView(button, params);
            register.accept(button, item.label);
        }
        return grid;
    }
}
