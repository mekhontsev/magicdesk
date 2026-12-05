package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** Control Panel's ordinary Android tasks, never the Desktop switcher. */
final class IndependentApplicationsDialog {
    private record Entry(TaskRepository.TaskEntry task, AppItem app, String title, String detail) { }
    private interface Loaded { void complete(List<Entry> entries, Throwable error); }

    private final Activity activity;
    private final DesktopDisplayInfo display;
    private final Runnable changed;
    private final DesktopUiFactory ui;
    private final WindowsAdapter adapter = new WindowsAdapter();
    private final AlertDialog dialog;
    private List<Entry> items;
    private boolean busy;

    private IndependentApplicationsDialog(Activity activity, DesktopDisplayInfo display,
            Runnable changed, List<Entry> items) {
        this.activity = activity;
        this.display = display;
        this.changed = changed;
        this.items = items;
        ui = new DesktopUiFactory(activity);
        dialog = UiDialogs.builder(activity)
                .setTitle(activity.getString(R.string.display_independent_apps) + " [" + display.id + "]")
                .setAdapter(adapter, null)
                .setNegativeButton(android.R.string.cancel, null).create();
    }

    static void show(Activity activity, DesktopDisplayInfo display, Runnable changed) {
        load(activity, display, (items, error) -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (error != null) { failure(activity, error); return; }
            final var picker = new IndependentApplicationsDialog(activity, display, changed, items);
            picker.dialog.show();
            picker.dialog.getListView().setOnItemClickListener((parent, row, position, id) -> {
                if (position < picker.items.size()) picker.control(picker.items.get(position), false);
            });
        });
    }

    private static void load(Activity activity, DesktopDisplayInfo display, Loaded loaded) {
        final List<AppItem> known = ApplicationCatalog.get(activity).androidApps(true);
        TaskCommandQueue.execute(() -> {
            try {
                DesktopDisplayCatalog.require(display.id, display.uniqueId);
                final var snapshot = ApplicationTaskPlacement.independentSnapshot(TaskRepository.loadAllNow(),
                        display.id, DesktopRuntimeBridge.hasWorkspace(display.id));
                if (!snapshot.available) { throw new IOException(snapshot.error); }
                final List<Entry> items = entries(activity, snapshot.tasks, known);
                activity.runOnUiThread(() -> loaded.complete(items, null));
            } catch (IOException | RuntimeException error) {
                activity.runOnUiThread(() -> loaded.complete(List.of(), error));
            }
        });
    }

    private static List<Entry> entries(Activity activity, List<TaskRepository.TaskEntry> tasks, List<AppItem> known) {
        final LauncherAppRepository repository = new LauncherAppRepository(activity);
        final List<Entry> entries = new ArrayList<>();
        final var counts = new HashMap<String, Integer>();
        for (final var task : RunningTasks.select(tasks, repository.profile(), -1, null)) {
            final AppItem app = repository.findOrLoadTask(known, task, true);
            var labels = TaskTitle.describe(activity, app, task);
            entries.add(new Entry(task, app, labels.title(), labels.detail()));
            counts.merge(labels.title(), 1, Integer::sum);
        }
        if (counts.size() < entries.size()) entries.replaceAll(item -> {
            if (counts.get(item.title()) == 1) return item;
            String id = activity.getString(R.string.independent_window_id, item.task().taskId);
            return new Entry(item.task(), item.app(), item.title(), item.detail().isEmpty() ? id : item.detail() + " | " + id);
        });
        return entries;
    }

    private boolean alive() { return dialog.isShowing() && !activity.isFinishing() && !activity.isDestroyed(); }

    private void control(Entry item, boolean close) {
        if (busy || !alive()) return;
        busy = true;
        adapter.notifyDataSetChanged();
        final TaskRepository.ActionCallback callback = result -> activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            changed.run();
            if (!alive()) return;
            if (result.success && !close) { dialog.dismiss(); return; }
            if (!result.success) failure(activity, new IOException(result.message));
            load(activity, display, (entries, error) -> {
                if (!alive()) return;
                busy = false;
                if (error != null) failure(activity, error);
                else items = entries;
                adapter.notifyDataSetChanged();
            });
        });
        if (close) MagicDeskRuntime.closeTask(item.task(), display, callback);
        else ApplicationTaskPlacement.showIndependent(item.task(), display, callback);
    }

    private final class WindowsAdapter extends BaseAdapter {
        @Override public int getCount() { return Math.max(1, items.size()); }
        @Override public Object getItem(int position) { return items.isEmpty() ? null : items.get(position); }
        @Override public long getItemId(int position) { return items.isEmpty() ? -1 : items.get(position).task().taskId; }
        @Override public boolean hasStableIds() { return true; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) { return !busy && !items.isEmpty(); }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            if (items.isEmpty()) {
                final TextView empty = new TextView(activity);
                empty.setText(R.string.display_no_independent_apps);
                empty.setPadding(ui.dp(24), ui.dp(16), ui.dp(24), ui.dp(16));
                return empty;
            }
            final Entry item = items.get(position);
            final LinearLayout row = new LinearLayout(activity);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(ui.dp(16), ui.dp(8), ui.dp(8), ui.dp(8));
            row.setMinimumHeight(ui.dp(72));
            final ImageView icon = new ImageView(activity);
            icon.setImageDrawable(item.app() == null ? activity.getPackageManager().getDefaultActivityIcon() : item.app().icon);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(icon, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)));
            final LinearLayout labels = new LinearLayout(activity);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setPadding(ui.dp(12), 0, ui.dp(8), 0);
            final TextView title = new TextView(activity);
            title.setText(item.title());
            UiAppearance.text(title, UiColor.TEXT);
            title.setTextSize(16);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            labels.addView(title);
            final String hint = item.detail();
            if (!hint.isEmpty()) {
                final TextView detail = new TextView(activity);
                detail.setText(hint);
                detail.setTextSize(12);
                UiAppearance.text(detail, UiColor.MUTED);
                detail.setMaxLines(2);
                detail.setEllipsize(TextUtils.TruncateAt.END);
                labels.addView(detail);
            }
            row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            row.setAlpha(busy ? 0.5f : 1f);
            final ImageButton close = ui.menuIconButton(R.drawable.ic_close, R.string.action_close_window);
            close.setContentDescription(activity.getString(R.string.independent_close_window, item.title()));
            close.setTooltipText(close.getContentDescription());
            close.setEnabled(!busy);
            close.setFocusable(false);
            close.setOnClickListener(view -> control(item, true));
            row.addView(close, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
            return row;
        }
    }

    private static void failure(Activity activity, Throwable error) {
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            Toast.makeText(activity, ShellAccess.usefulMessage(error), Toast.LENGTH_LONG).show();
        }
    }
}
