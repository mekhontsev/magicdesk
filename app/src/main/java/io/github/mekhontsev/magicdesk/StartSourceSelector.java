package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.Menu;
import android.widget.Button;
import android.widget.PopupMenu;
import io.github.mekhontsev.magicdesk.ShellComposition.Section;
import java.util.List;
import java.util.function.Supplier;

/** Navigation belongs to this Start. Only the initial choice is shared by hosts of the same kind. */
final class StartSourceSelector {
    private final SharedPreferences preferences;
    private final String preference;
    private String preferred;
    private PopupMenu popup;

    StartSourceSelector(Context context, StartMenuScope scope) {
        preferences = context.getSharedPreferences("start_sources", Context.MODE_PRIVATE);
        preference = scope.name();
        preferred = preferences.getString(preference, StartEntrySource.ALL.key());
    }

    static int title(Section section) {
        return switch (section) {
            case RECENT -> R.string.section_recent;
            case APPS -> R.string.section_apps;
            case ANDROID -> R.string.start_section_android;
            case MAGICDESK -> R.string.start_section_magicdesk;
            case TERMUX -> R.string.start_section_termux;
            case LINUX -> R.string.start_section_linux;
            case SHORTCUTS -> R.string.start_section_shortcuts;
            case RUNNING -> R.string.section_running;
            case TOOLS -> R.string.section_tools;
        };
    }

    private static String label(Context context, StartEntrySource choice) {
        if (choice.environment() != null) return choice.environment().label(context);
        return context.getString(choice.section() == Section.APPS ? R.string.start_all_apps : title(choice.section()));
    }

    void attach(Button tab, DesktopUiFactory ui, Supplier<List<StartMenuEntry>> catalog, Runnable changed) {
        var arrow = tab.getContext().getDrawable(R.drawable.ic_arrow_down);
        arrow.setBounds(0, 0, ui.dp(16), ui.dp(16));
        tab.setCompoundDrawablesRelative(null, null, arrow, null);
        tab.setCompoundDrawablePadding(ui.dp(2));
        tab.setMaxWidth(ui.dp(156));
        tab.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        tab.setOnClickListener(v -> show(tab, StartEntrySource.choices(catalog.get(),
                tab.getContext().getPackageName(), preferred), changed));
    }

    boolean pending(ApplicationCatalog.Snapshot catalog) {
        return StartEntrySource.pending(preferred, catalog);
    }

    StartEntrySource bind(Button tab, List<StartMenuEntry> entries) {
        var context = tab.getContext();
        var selected = entries.isEmpty() || preferred.equals(StartEntrySource.ALL.key()) ? StartEntrySource.ALL
                : StartEntrySource.choices(entries, context.getPackageName(), preferred).selected();
        String text = selected.environment() != null ? selected.environment().name()
                : context.getString(title(selected.section()));
        if (!text.contentEquals(tab.getText())) tab.setText(text);
        tab.setTooltipText(label(context, selected));
        return selected;
    }

    private void show(Button tab, StartEntrySource.Choices choices, Runnable changed) {
        dismiss();
        var context = tab.getContext();
        popup = new PopupMenu(context, tab, Gravity.CENTER_HORIZONTAL);
        var menu = popup.getMenu();
        for (var source : choices.sources()) {
            if (source.section() == Section.LINUX && choices.environments().size() > 1) {
                var linux = menu.addSubMenu(1, Menu.NONE, Menu.NONE, R.string.start_section_linux);
                add(linux, context.getString(R.string.start_all_linux_apps), source,
                        source.equals(choices.selected()), changed);
                for (var guest : choices.environments())
                    add(linux, label(context, guest), guest, guest.equals(choices.selected()), changed);
                linux.setGroupCheckable(0, true, true);
            } else {
                add(menu, label(context, source), source, source.section() == choices.selected().section(), changed);
            }
        }
        menu.setGroupCheckable(0, true, true);
        popup.setOnDismissListener(closed -> { if (popup == closed) popup = null; });
        popup.show();
    }

    private void add(Menu menu, String text, StartEntrySource choice, boolean checked, Runnable changed) {
        menu.add(text).setCheckable(true).setChecked(checked).setOnMenuItemClickListener(item -> {
            preferred = choice.key();
            preferences.edit().putString(preference, preferred).apply();
            changed.run();
            return true;
        });
    }

    void dismiss() {
        if (popup != null) popup.dismiss();
        popup = null;
    }
}
