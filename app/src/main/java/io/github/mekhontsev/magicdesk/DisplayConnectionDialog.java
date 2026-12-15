package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Selects a catalog identity; a connection is never configured by running the application. */
final class DisplayConnectionDialog {
    private DisplayConnectionDialog() { }

    static void show(Activity activity, Runnable changed) {
        var current = DisplayConnectionAction.read(activity);
        var choices = new ArrayList<DisplayConnectionAction.Choice>();
        choices.add(DisplayConnectionAction.Choice.NONE);
        boolean available = ShellAccess.isReady();
        if (available) {
            choices.add(DisplayConnectionAction.Choice.RESUME);
            if (RuntimeCapabilities.allowsDesktop(android.os.Build.VERSION.SDK_INT)) {
                choices.add(DisplayConnectionAction.Choice.DESKTOP);
                choices.add(DisplayConnectionAction.Choice.PORTABLE);
            }
        }
        var labels = new ArrayList<String>();
        for (var option : choices) labels.add(option.title(activity));
        int selected = choices.indexOf(current);
        if (available) {
            if (!(current instanceof DisplayConnectionAction.Choice)) selected = choices.size();
            labels.add(activity.getString(R.string.connection_application));
        }
        Consumer<DisplayConnectionAction> save = action -> {
            DisplayConnectionAction.save(activity, action);
            changed.run();
        };
        UiDialogs.builder(activity).setTitle(available ? R.string.connection_title : R.string.capability_access_required)
                .setSingleChoiceItems(labels.toArray(new String[0]), selected, (dialog, index) -> {
                    dialog.dismiss();
                    if (index == choices.size()) pick(activity, save);
                    else save.accept(choices.get(index));
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private static void pick(Activity activity, Consumer<DisplayConnectionAction> save) {
        var catalog = ApplicationCatalog.get(activity);
        var column = UiToolLayout.column(activity);
        var search = new EditText(activity);
        search.setSingleLine(true);
        search.setHint(R.string.search_phone_apps_hint);
        int inset = UiToolLayout.dp(activity, 16);
        column.setPadding(inset, 0, inset, 0);
        column.addView(search);
        var list = new ListView(activity);
        column.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                UiToolLayout.dp(activity, 360)));
        var empty = new TextView(activity);
        empty.setPadding(inset, inset, inset, inset);
        column.addView(empty);
        list.setEmptyView(empty);
        var adapter = new ArrayAdapter<StartMenuEntry>(activity, android.R.layout.simple_list_item_2,
                android.R.id.text1) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                var row = recycled != null ? recycled : activity.getLayoutInflater()
                        .inflate(android.R.layout.simple_list_item_2, parent, false);
                var item = getItem(position);
                ((TextView) row.findViewById(android.R.id.text1)).setText(item.label);
                ((TextView) row.findViewById(android.R.id.text2)).setText(item.app != null ? item.app.packageName
                        : activity.getString(item.desktopApplication.shortcut.execBackend.title()));
                UiAppearance.contents(row);
                return row;
            }
        };
        list.setAdapter(adapter);
        class Options implements Runnable {
            List<DesktopApplicationRepository.Entry> desktop = List.of();
            boolean loading = true;
            List<StartMenuEntry> items = List.of();
            @Override public void run() {
                var snapshot = catalog.snapshot();
                var applications = new java.util.ArrayList<StartMenuEntry>();
                snapshot.addApplications(applications, catalog.profileEntries().local(), desktop);
                items = ApplicationCatalog.sortedUnique(applications).stream()
                        .filter(item -> item.app != null ? item.app.reference != null
                                : item.desktopApplication.shortcut.graphics != null
                                && !item.desktopApplication.desktopFilePath.isBlank()).toList();
                empty.setText(loading || snapshot.android().loading() || snapshot.guest().loading()
                        || snapshot.termux().loading() ? R.string.apps_loading : R.string.status_no_apps);
                filter();
            }

            void filter() {
                String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
                adapter.setNotifyOnChange(false);
                adapter.clear();
                for (var item : items) {
                    if (query.isEmpty() || item.label.toLowerCase(Locale.ROOT).contains(query)
                            || item.app != null && item.app.packageName.toLowerCase(Locale.ROOT).contains(query))
                        adapter.add(item);
                }
                adapter.notifyDataSetChanged();
            }
        }
        var options = new Options();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void afterTextChanged(Editable ignored) { options.filter(); }
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
        });
        var dialog = UiDialogs.builder(activity).setTitle(R.string.connection_application).setView(column)
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(ignored -> catalog.unsubscribe(options)).show();
        list.setOnItemClickListener((parent, view, position, id) -> {
            try {
                save.accept(DisplayConnectionAction.application(activity, adapter.getItem(position)));
                dialog.dismiss();
            } catch (RuntimeException error) {
                Toast.makeText(activity, activity.getString(R.string.connection_failed,
                        ShellAccess.usefulMessage(error)), Toast.LENGTH_LONG).show();
            }
        });
        catalog.subscribe(options);
        catalog.refresh();
        options.run();
        LauncherEntries.IO.execute(() -> {
            try {
                var desktop = DesktopApplicationRepository.load();
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing()) return;
                    options.desktop = desktop;
                    options.loading = false;
                    options.run();
                });
            } catch (Exception error) {
                CompatibilityDiagnostics.record("DISPLAY-ACTION-003", "Cannot read Desktop applications", "", error);
                activity.runOnUiThread(() -> {
                    if (dialog.isShowing()) { options.loading = false; options.run(); }
                });
            }
        });
    }
}
