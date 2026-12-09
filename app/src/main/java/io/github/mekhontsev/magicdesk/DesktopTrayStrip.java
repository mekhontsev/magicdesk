package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.Menu;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import io.github.mekhontsev.magicdesk.hosted.HostedTrayItem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.Set;

/** Tray presentation for one shell. The theme owns panel order; hiding an indicator is a user choice. */
final class DesktopTrayStrip implements AutoCloseable {
    private final DesktopShellActivity activity;
    private final DesktopUiFactory ui;
    private final SharedPreferences prefs;
    private final Runnable relayout;
    private final Runnable trayChanged = this::refresh;
    private final SharedPreferences.OnSharedPreferenceChangeListener preferencesChanged = (p, k) -> refresh(true);
    private final Map<ShellComposition.Kind, View> system = new LinkedHashMap<>();
    private final Map<LinuxTray.Icon, ImageButton> buttons = new LinkedHashMap<>();
    private final ImageButton overflow, controls;
    final LinearLayout strip;
    private PopupMenu popup;
    private Runnable refill;
    private boolean vertical;
    private boolean reachable;
    private Set<ShellComposition.Kind> available = Set.of();
    private int extent;

    DesktopTrayStrip(DesktopShellActivity activity, DesktopUiFactory ui, ImageButton controls, Runnable relayout) {
        this.activity = activity;
        this.ui = ui;
        this.controls = controls;
        this.relayout = relayout;
        strip = new LinearLayout(activity);
        overflow = button(R.drawable.ic_more, R.string.tray_show_hidden);
        activity.registerAutomationUiElement(overflow, "taskbar.tray_overflow", "button", activity.getString(R.string.tray_show_hidden));
        overflow.setOnClickListener(v -> show(v, this::overflowMenu));
        prefs = activity.getSharedPreferences("desktop.tray", Context.MODE_PRIVATE);
        prefs.registerOnSharedPreferenceChangeListener(preferencesChanged);
        LinuxTray.listen(trayChanged);
    }

    void system(ShellComposition.Kind kind, View view) {
        system.put(kind, view);
        Runnable menu = () -> show(view, m -> visibility(m, kind.name(), false));
        view.setOnContextClickListener(v -> { if (!reachable) return false; menu.run(); return true; });
        view.setOnLongClickListener(v -> { if (!reachable) return false; menu.run(); return true; });
    }

    private ImageButton button(int image, int label) {
        return ui.taskbarIconButton(image, label, activity.isCompactDesktopPreview());
    }

    boolean hidden(ShellComposition.Kind kind) {
        return reachable && available.contains(kind) && system.containsKey(kind) && prefs.getBoolean(kind.name(), false);
    }

    void configure(Set<ShellComposition.Kind> kinds) {
        if (available.equals(kinds)) return;
        available = Set.copyOf(kinds);
        reachable = kinds.contains(ShellComposition.Kind.QUICK_CONTROLS);
        refresh();
    }

    private boolean hidden(LinuxTray.Icon icon) {
        return prefs.getBoolean(icon.preference(), icon.item().status() == HostedTrayItem.PASSIVE);
    }

    private void visibility(Menu menu, String key, boolean hidden) {
        menu.add(hidden ? R.string.tray_show_icon : R.string.tray_hide_icon).setOnMenuItemClickListener(item -> {
            prefs.edit().putBoolean(key, !hidden).apply();
            return true;
        });
    }

    private static String label(LinuxTray.Icon icon) {
        String label = icon.item().label();
        return label.isEmpty() ? icon.application() : label;
    }

    private void show(View anchor, Consumer<Menu> content) {
        if (popup != null) popup.dismiss();
        PopupMenu current = new PopupMenu(activity, anchor);
        popup = current;
        refill = () -> { current.getMenu().clear(); content.accept(current.getMenu()); };
        refill.run();
        current.setOnDismissListener(p -> { if (popup == p) { popup = null; refill = null; } });
        current.show();
    }

    private void overflowMenu(Menu menu) {
        for (var entry : system.entrySet()) {
            if (!hidden(entry.getKey()) || entry.getValue().getParent() == null) continue;
            Menu sub = menu.addSubMenu(entry.getValue().getContentDescription());
            sub.add(R.string.action_open).setOnMenuItemClickListener(i -> {
                entry.getValue().performClick(); return true;
            });
            visibility(sub, entry.getKey().name(), true);
        }
        for (var icon : LinuxTray.icons()) {
            if (!hidden(icon)) continue;
            menu.add(label(icon)).setOnMenuItemClickListener(item -> {
                openMenu(overflow, icon);
                return true;
            });
        }
    }

    private void openMenu(View anchor, LinuxTray.Icon icon) {
        if (!icon.live()) return;
        if (icon.item().has(HostedTrayItem.HAS_MENU)) icon.menuShown();
        show(anchor, menu -> fillIcon(menu, icon));
    }

    private void fillIcon(Menu menu, LinuxTray.Icon icon) {
        if (!icon.live()) return;
        menu.add(R.string.action_open).setOnMenuItemClickListener(i -> { icon.act(HostedTrayItem.ACTIVATE); return true; });
        if (icon.menu() != null) append(menu, LinuxTrayMenus.entries(icon.menu(), icon::choose));
        visibility(menu, icon.preference(), hidden(icon));
    }

    private static void append(Menu menu, List<LinuxTrayMenus.Entry> entries) {
        int group = 1;
        for (var entry : LinuxTrayMenus.Entry.shown(entries)) {
            if (entry.separator()) { group++; continue; }
            if (!entry.children().isEmpty()) {
                var sub = menu.addSubMenu(group, Menu.NONE, Menu.NONE, entry.label());
                sub.getItem().setEnabled(entry.enabled());
                append(sub, entry.children());
            } else {
                var item = menu.add(group, Menu.NONE, Menu.NONE, entry.label()).setEnabled(entry.enabled());
                if (entry.mark() != LinuxTrayMenus.Entry.Mark.NONE)
                    item.setCheckable(true).setChecked(entry.mark() == LinuxTrayMenus.Entry.Mark.CHECKED);
                item.setOnMenuItemClickListener(i -> { entry.action().run(); return true; });
            }
        }
    }

    private ImageButton create(LinuxTray.Icon icon) {
        ImageButton view = button(R.drawable.ic_apps, R.string.action_open);
        Runnable menu = () -> openMenu(view, icon);
        view.setOnClickListener(v -> { if (icon.item().has(HostedTrayItem.ITEM_IS_MENU)) menu.run();
            else icon.act(HostedTrayItem.ACTIVATE); });
        view.setOnLongClickListener(v -> { menu.run(); return true; });
        view.setOnContextClickListener(v -> { menu.run(); return true; });
        view.setOnGenericMotionListener((v, event) -> {
            float delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (event.getActionMasked() != MotionEvent.ACTION_SCROLL || delta == 0) return false;
            icon.act(delta > 0 ? HostedTrayItem.SCROLL_UP : HostedTrayItem.SCROLL_DOWN);
            return true;
        });
        return view;
    }

    void refresh() { refresh(false); }

    private void refresh(boolean visibilityChanged) {
        List<LinuxTray.Icon> icons = LinuxTray.icons();
        buttons.keySet().retainAll(icons);
        List<View> visible = new ArrayList<>();
        boolean more = system.keySet().stream().anyMatch(this::hidden);
        for (var icon : icons) {
            if (hidden(icon)) { more = true; continue; }
            ImageButton view = buttons.computeIfAbsent(icon, this::create);
            var image = icon.image();
            if (image != view.getTag()) {
                view.setTag(image);
                if (image == null) UiAppearance.icon(view, R.drawable.ic_apps, UiColor.TEXT);
                else {
                    view.setImageBitmap(image);
                    view.setImageTintList(icon.symbolic() ? android.content.res.ColorStateList.valueOf(
                            UiAppearance.color(activity, UiColor.TEXT)) : null);
                }
            }
            String label = label(icon);
            view.setContentDescription(label);
            view.setTooltipText(icon.item().tooltip().isEmpty() ? label : icon.item().tooltip());
            activity.registerAutomationUiElement(view, "taskbar.linux." +
                    DesktopAutomationUiRegistry.segment(icon.preference()), "button", label);
            visible.add(view);
        }
        if (more) visible.add(overflow);
        visible.add(controls);
        int previous = strip.getChildCount();
        for (int i = strip.getChildCount() - 1; i >= 0; i--)
            if (!visible.contains(strip.getChildAt(i))) strip.removeViewAt(i);
        for (int i = 0; i < visible.size(); i++) {
            View v = visible.get(i);
            if (strip.indexOfChild(v) == i) continue;
            strip.removeView(v);
            strip.addView(v, i, params());
        }
        if (refill != null) refill.run();
        if (previous != visible.size() || visibilityChanged) relayout.run();
    }

    int buttonCount() { return strip.getChildCount(); }

    void sizeButtons(boolean axis, int pixels) {
        if (vertical != axis || extent != pixels) {
            vertical = axis; extent = pixels;
            strip.setOrientation(axis ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            for (int i = 0; i < strip.getChildCount(); i++) strip.getChildAt(i).setLayoutParams(params());
        }
    }

    private LinearLayout.LayoutParams params() {
        return new LinearLayout.LayoutParams(vertical ? -1 : extent, vertical ? extent : -1);
    }

    @Override public void close() {
        LinuxTray.unlisten(trayChanged);
        prefs.unregisterOnSharedPreferenceChangeListener(preferencesChanged);
        if (popup != null) popup.dismiss();
        buttons.clear();
    }
}
