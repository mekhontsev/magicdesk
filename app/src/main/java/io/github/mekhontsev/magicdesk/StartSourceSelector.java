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
    private final ApplicationCatalog catalog;
    private Distribution proot;

    // A guest login is opt-in for this browser. Do not persist it or publish a late result to another source.
    private final class Distribution {
        final TermuxIntegration.Endpoint endpoint;
        final String name;
        final ApplicationCatalogSource<StartMenuEntry> apps;

        Distribution(Context context, TermuxIntegration.Endpoint endpoint, String name, Runnable changed) {
            this.endpoint = endpoint;
            this.name = name;
            var environment = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.PROOT, name);
            apps = new ApplicationCatalogSource<>(done ->
                    TermuxApplicationSource.load(context, endpoint, environment, (entries, error, available) ->
                            done.publish(entries.stream().map(StartMenuEntry::desktopApplication).toList(), error, available)),
                    () -> { if (proot == this && inProot()) changed.run(); });
        }
    }

    StartSourceSelector(Context context, StartMenuScope scope) {
        catalog = ApplicationCatalog.get(context);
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
        if (inProot()) return proot.apps.snapshot().loading();
        return StartEntrySource.pending(preferred, catalog);
    }

    boolean inProot() {
        return proot != null && proot.endpoint == catalog.termuxEndpoint();
    }

    void refreshProot() { proot.apps.refresh(null); }
    String error() { return inProot() ? proot.apps.snapshot().error() : ""; }

    StartEntrySource.Listing separateListing() {
        if (inProot()) {
            var snapshot = proot.apps.snapshot();
            return new StartEntrySource.Listing(new StartEntrySource(Section.TERMUX, null),
                    snapshot.loading() || !snapshot.error().isEmpty() ? List.of() : snapshot.entries());
        }
        // An unresolved source is an empty scoped search, not permission to search all files.
        Section pending = StartEntrySource.pendingSource(preferred, catalog.snapshot());
        return pending == null ? null : new StartEntrySource.Listing(new StartEntrySource(pending, null), List.of());
    }

    StartEntrySource selection(List<StartMenuEntry> entries, String ownPackage) {
        return entries.isEmpty() || preferred.equals(StartEntrySource.ALL.key()) ? StartEntrySource.ALL
                : StartEntrySource.choices(entries, ownPackage, preferred).selected();
    }

    void bind(Button tab, StartEntrySource selected) {
        var context = tab.getContext();
        String text = inProot() ? proot.name : selected.environment() != null ? selected.environment().name()
                : context.getString(title(selected.section()));
        if (!text.contentEquals(tab.getText())) tab.setText(text);
        tab.setTooltipText(inProot() ? "PRoot: " + proot.name : label(context, selected));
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
        var endpoint = catalog.termuxEndpoint();
        if (endpoint != null) menu.add(R.string.command_app_proot_method).setChecked(inProot()).setOnMenuItemClickListener(item -> {
            showDistributions(tab, endpoint, changed);
            return true;
        });
        menu.setGroupCheckable(0, true, true);
        popup.setOnDismissListener(closed -> { if (popup == closed) popup = null; });
        popup.show();
    }

    private void showDistributions(Button tab, TermuxIntegration.Endpoint endpoint, Runnable changed) {
        var context = tab.getContext();
        var chooser = new PopupMenu(context, tab, Gravity.CENTER_HORIZONTAL);
        var menu = chooser.getMenu();
        menu.add(R.string.command_app_proot_loading).setEnabled(false);
        popup = chooser;
        chooser.setOnDismissListener(closed -> { if (popup == closed) popup = null; });
        chooser.show();
        try {
            TermuxApplicationSource.distributions(context, endpoint, (names, error) -> {
                if (popup != chooser) return;
                if (endpoint != catalog.termuxEndpoint()) { chooser.dismiss(); return; }
                menu.clear();
                if (names.isEmpty()) menu.add(error.isEmpty()
                        ? context.getString(R.string.command_app_proot_empty) : error).setEnabled(false);
                for (String name : names) menu.add(name).setOnMenuItemClickListener(item -> {
                    if (endpoint != catalog.termuxEndpoint()) return true;
                    proot = new Distribution(context, endpoint, name, changed);
                    proot.apps.ensureLoaded();
                    return true;
                });
            });
        } catch (RuntimeException error) {
            menu.clear();
            menu.add(ShellAccess.usefulMessage(error)).setEnabled(false);
        }
    }

    private void add(Menu menu, String text, StartEntrySource choice, boolean checked, Runnable changed) {
        menu.add(text).setCheckable(true).setChecked(!inProot() && checked).setOnMenuItemClickListener(item -> {
            proot = null;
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
