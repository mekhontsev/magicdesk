package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** Shared picker for retained PTYs and Termux-owned tmux sessions, without Desktop ownership. */
final class TerminalSessionsDialog {
    private final Activity activity;
    private final ToolLaunchTarget target;
    private final String uniqueId;
    private final DesktopLaunchPresentation presentation;
    private final SessionsAdapter adapter = new SessionsAdapter();
    private final TextView status;
    private final AlertDialog dialog;
    private final android.widget.ListPopupWindow dropdown;
    private final java.util.function.Consumer<Intent> selection;
    private List<TerminalSessions.Item> items = List.of();
    private TmuxSessionProvider.Snapshot tmux;
    private boolean loading;
    private final OperationResources queries = new OperationResources();

    private TerminalSessionsDialog(Activity activity, ToolLaunchTarget target, String uniqueId,
            DesktopLaunchPresentation presentation, View anchor, java.util.function.Consumer<Intent> selection) {
        this.activity = activity;
        this.target = target;
        this.uniqueId = uniqueId;
        this.presentation = presentation;
        this.selection = selection;
        status = new TextView(activity);
        status.setTextSize(13);
        status.setPadding(dp(24), dp(8), dp(24), dp(8));
        UiAppearance.text(status, UiColor.MUTED);
        dialog = anchor != null ? null : UiDialogs.builder(activity).setTitle(R.string.terminal_sessions)
                .setAdapter(adapter, (picker, index) -> open(items.get(index)))
                .setPositiveButton(R.string.terminal_new, null)
                .setNeutralButton(R.string.action_refresh, null)
                .setNegativeButton(android.R.string.cancel, null).create();
        dropdown = anchor == null ? null : new android.widget.ListPopupWindow(activity);
        if (dialog != null) dialog.setOnDismissListener(ignored -> queries.close());
        if (dropdown != null) {
            dropdown.setOnDismissListener(queries::close);
            dropdown.setAnchorView(anchor);
            dropdown.setModal(true);
            dropdown.setBackgroundDrawable(UiAppearance.paint(activity, UiColor.PANEL, dp(8), UiColor.HOVER));
            dropdown.setInputMethodMode(android.widget.ListPopupWindow.INPUT_METHOD_NOT_NEEDED);
            dropdown.setWidth(Math.min(dp(360), activity.getResources().getDisplayMetrics().widthPixels - dp(24)));
            dropdown.setAdapter(adapter);
            dropdown.setPromptView(status);
            dropdown.setOnItemClickListener((parent, view, position, id) -> {
                if (position == items.size()) create();
                else open(items.get(position));
            });
        }
    }

    static void show(Activity activity) {
        show(activity, currentTarget(activity), null);
    }

    static void create(Activity activity) {
        new TerminalSessionsDialog(activity, currentTarget(activity), null,
                DesktopLaunchPresentation.automatic(), null, null).create();
    }

    private static ToolLaunchTarget currentTarget(Activity activity) {
        return DesktopRuntimeBridge.resolveToolTarget("auto", activity.getDisplay() == null
                ? 0 : activity.getDisplay().getDisplayId());
    }

    static void show(Activity activity, ToolLaunchTarget target, String uniqueId) {
        show(activity, target, uniqueId, DesktopLaunchPresentation.automatic());
    }

    static void show(Activity activity, ToolLaunchTarget target, String uniqueId, DesktopLaunchPresentation presentation) {
        final var picker = new TerminalSessionsDialog(activity, target, uniqueId, presentation, null, null);
        picker.showPicker();
    }

    static void select(Activity activity, java.util.function.Consumer<Intent> selection) {
        new TerminalSessionsDialog(activity, currentTarget(activity), null,
                DesktopLaunchPresentation.automatic(), null, selection).showPicker();
    }

    private void showPicker() {
        final var picker = this;
        picker.dialog.show();
        picker.dialog.getListView().addFooterView(picker.status, null, false);
        picker.dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> picker.create());
        picker.dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> picker.load());
        picker.dialog.getListView().setOnItemLongClickListener((parent, view, position, id) -> {
            picker.actions(picker.items.get(position)); return true;
        });
        picker.load();
    }

    static void showDropdown(Activity activity, View anchor) {
        showDropdown(activity, anchor, null);
    }

    static void showDropdown(Activity activity, View anchor, java.util.function.Consumer<Intent> selection) {
        final var picker = new TerminalSessionsDialog(activity, currentTarget(activity), null,
                DesktopLaunchPresentation.automatic(), anchor, selection);
        picker.dropdown.show();
        picker.dropdown.getListView().setOnItemLongClickListener((parent, view, position, id) -> {
            if (position >= picker.items.size()) return false;
            picker.actions(picker.items.get(position));
            return true;
        });
        picker.load();
    }

    private void dismiss() {
        if (dialog != null) dialog.dismiss();
        if (dropdown != null) dropdown.dismiss();
    }

    private void load() {
        if (loading || !alive()) return;
        loading = true;
        render();
        var guest = ConsoleTerminalRegistry.guestTmuxEnvironment(currentTerminalId());
        if (guest != null) {
            var slot = queries.reserve();
            try {
                slot.attach(GuestTmux.list(activity, guest, (snapshot, error) -> activity.runOnUiThread(() -> {
                    slot.close();
                    if (!alive() || snapshot == null || !snapshot.available) return;
                    ConsoleTerminalRegistry.observeGuestTmux(guest, snapshot);
                    render();
                })));
            } catch (RuntimeException unavailable) { slot.close(); result(unavailable); }
        }
        status.setText(R.string.console_tmux_loading);
        status.setVisibility(View.VISIBLE);
        if (!TermuxIntegration.isAvailable(activity)) {
            loading = false;
            tmux = null;
            render();
            status.setText(R.string.terminal_no_sessions);
            status.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
            return;
        }
        TmuxSessionProvider.list(activity, (snapshot, error) -> activity.runOnUiThread(() -> {
            loading = false;
            if (!alive()) return;
            tmux = snapshot;
            ConsoleTerminalRegistry.observeTmuxNames(snapshot);
            render();
            final String message = error != null ? activity.getString(R.string.console_tmux_list_failed,
                    ShellAccess.usefulMessage(error)) : snapshot != null && !snapshot.available ? snapshot.detail
                    : items.isEmpty() ? activity.getString(R.string.terminal_no_sessions) : "";
            status.setText(message);
            status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        }));
    }

    private boolean alive() {
        return (dialog != null ? dialog.isShowing() : dropdown.isShowing())
                && !activity.isFinishing() && !activity.isDestroyed();
    }

    private void render() {
        items = TerminalSessions.merge(ConsoleTerminalRegistry.list(), tmux, currentTerminalId());
        adapter.notifyDataSetChanged();
    }

    private String currentTerminalId() {
        return activity instanceof CommandConsoleActivity console ? console.attachedTerminalId() : null;
    }

    private String title(TerminalSessions.Item item) {
        return item.title(activity);
    }

    private void open(TerminalSessions.Item item) {
        if (item.terminal() != null) openIntent(CommandConsoleActivity.attachIntent(activity, item.terminal()));
        else TmuxSessionProvider.resolve(activity, item.tmux(), this::tmuxSelected);
    }

    private void openIntent(Intent intent) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        dismiss();
        if (selection != null) selection.accept(intent);
        else TerminalSessions.open(activity, intent, target, uniqueId, presentation, this::result);
    }

    private void tmuxSelected(TmuxSessionProvider.Selection selected, Throwable error) {
        activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (error != null) { result(error); return; }
            openIntent(TerminalSessions.tmuxIntent(activity, selected));
        });
    }

    private void create() {
        final RuntimeCapabilities capabilities = RuntimeCapabilities.current(activity);
        final java.util.ArrayList<Integer> choices = new java.util.ArrayList<>();
        choices.add(R.string.console_app_title);
        if (capabilities.missing(RuntimeCapabilities.Service.SHELL).isEmpty()) choices.add(DesktopExecBackend.SHELL.title());
        choices.add(R.string.guest_environments);
        if (capabilities.missing(RuntimeCapabilities.Service.TERMUX).isEmpty()) {
            choices.add(R.string.console_termux_title);
            choices.add(R.string.console_tmux_new_session);
        }
        UiDialogs.builder(activity).setTitle(R.string.terminal_new)
                .setItems(choices.stream().map(activity::getString).toArray(String[]::new),
                        (which, index) -> {
                            final int choice = choices.get(index);
                            if (choice == R.string.guest_environments) { chooseGuest(); return; }
                            if (choice == R.string.console_tmux_new_session) editName(activity.getString(R.string.console_tmux_new_session), "", name -> {
                                TmuxSessionProvider.prepare(activity, null, name, this::tmuxSelected);
                            });
                            else {
                                var backend = choice == R.string.console_app_title ? DesktopExecBackend.APP
                                        : choice == R.string.console_termux_title ? DesktopExecBackend.TERMUX : DesktopExecBackend.SHELL;
                                ConsolePreferences.select(activity, backend);
                                openIntent(CommandConsoleActivity.createPreparedCommandIntent(activity, "", "", backend));
                            }
                        }).show();
    }

    private void chooseGuest() {
        final var picker = UiDialogs.builder(activity).setTitle(R.string.guest_environments)
                .setMessage(R.string.guest_loading).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.capsule_list, (dialog, which) -> LauncherExportActivity.chooseCapsule(activity))
                .setNeutralButton(R.string.linux_install_title, (dialog, which) -> openInstaller()).create();
        picker.show();
        try {
            var request = GuestEnvironmentCatalog.load(activity, (entries, error) -> activity.runOnUiThread(() -> {
                if (!picker.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                if (entries.isEmpty()) {
                    picker.setMessage(error == null ? activity.getString(R.string.guest_empty) : ShellAccess.usefulMessage(error));
                    return;
                }
                picker.dismiss();
                if (error != null) Toast.makeText(activity, ShellAccess.usefulMessage(error), Toast.LENGTH_LONG).show();
                UiDialogs.builder(activity).setTitle(R.string.guest_environments)
                        .setPositiveButton(R.string.capsule_list, (dialog, which) -> LauncherExportActivity.chooseCapsule(activity))
                        .setAdapter(new GuestEnvironmentLabel.Adapter(activity,entries,true),
                                (dialog, index) -> {
                                    var entry = entries.get(index);
                                    guestActions(entry);
                                })
                        .setNeutralButton(R.string.linux_install_title, (dialog, which) -> openInstaller())
                        .setNegativeButton(android.R.string.cancel, null).show();
            }));
            picker.setOnDismissListener(dialog -> { try { request.close(); } catch (java.io.IOException ignored) { } });
        } catch (RuntimeException error) { picker.setMessage(ShellAccess.usefulMessage(error)); }
    }

    private void openInstaller() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        dismiss();
        ToolApplications.openSibling(activity, LinuxInstallActivity.createIntent(activity), this::result);
    }

    private void guestActions(GuestEnvironmentCatalog.Entry entry) {
        int defaults = io.github.mekhontsev.magicdesk.connections.R.string.session_defaults;
        int console = R.string.session_console;
        int usb = io.github.mekhontsev.magicdesk.connections.R.string.usb_title;
        var actions = new java.util.ArrayList<>(List.of(R.string.terminal_new, defaults, console,
                R.string.console_tmux_sessions, R.string.guest_launches));
        if (entry.backend() != DesktopExecBackend.TERMUX) actions.addAll(List.of(R.string.guest_install_application,
                io.github.mekhontsev.magicdesk.connections.R.string.folder_title,
                io.github.mekhontsev.magicdesk.connections.R.string.net_title));
        if (UsbSettings.supported(activity)) actions.add(usb);
        UiDialogs.builder(activity).setTitle(entry.label(activity))
                .setItems(actions.stream().map(activity::getString).toArray(String[]::new), (dialog, index) -> {
                    int action = actions.get(index);
                    try {
                        if (action == R.string.terminal_new) openEnvironment(entry);
                        else if (action == usb) usbSettings(entry);
                        else if (action == defaults) GuestSessionPreferences.console(activity, entry)
                                .showDefaults(activity, activity.getString(defaults) + ": " + entry.name());
                        else if (action == console) GuestSessionPreferences.console(activity, entry)
                                .show(activity, activity.getString(console) + ": " + entry.name());
                        else if (action == R.string.console_tmux_sessions) guestTmux(new GuestEnvironmentCatalog.Account(
                                entry, GuestSessionPreferences.console(activity, entry).resolve().user()));
                        else if (action == R.string.guest_launches) GuestLaunchesDialog.show(activity, entry);
                        else if (action == R.string.guest_install_application) LauncherExportActivity.openEnvironment(activity, entry);
                        else if (action == io.github.mekhontsev.magicdesk.connections.R.string.folder_title) GuestFolders.show(activity, entry);
                        else GuestNetworkSettings.show(activity, entry);
                    } catch (IllegalStateException unavailable) { result(unavailable); }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void usbSettings(GuestEnvironmentCatalog.Entry entry) {
        var context = activity.getApplicationContext();
        var commands = new CommandExecution(context, entry.backend());
        String scope = GuestPublication.scope(commands, entry.store());
        UsbSettings.show(UiDialogs.builder(activity), scope, () -> {
            if (commands.termux == null) GuestPublication.refresh(context, scope, this::result);
        });
    }

    private void openEnvironment(GuestEnvironmentCatalog.Entry entry) {
        GuestPublication.terminal(activity.getApplicationContext(), entry, endpoint -> {
            if (activity.isFinishing() || activity.isDestroyed()) throw new IllegalStateException("Console closed");
            openIntent(CommandConsoleActivity.createEnvironmentIntent(activity, entry, endpoint));
        }, this::result);
    }

    private void guestTmux(GuestEnvironmentCatalog.Account account) {
        String title = (account.user().isEmpty() ? "" : account.user() + "@") + account.entry().label(activity) + " : tmux";
        var loading = UiDialogs.builder(activity).setTitle(title).setMessage(R.string.console_tmux_loading)
                .setNegativeButton(android.R.string.cancel, null).show();
        try {
            var request = GuestTmux.list(activity, account, (snapshot, error) -> activity.runOnUiThread(() -> {
                if (!loading.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                if (error != null || !snapshot.available) {
                    loading.setMessage(error == null ? snapshot.detail : ShellAccess.usefulMessage(error));
                    return;
                }
                ConsoleTerminalRegistry.observeGuestTmux(account, snapshot);
                loading.dismiss();
                var picker = UiDialogs.builder(activity).setTitle(title);
                if (snapshot.sessions.isEmpty()) picker.setMessage(R.string.terminal_no_sessions);
                else picker.setItems(snapshot.sessions.stream().map(session -> session.name + "\n"
                        + activity.getResources().getQuantityString(R.plurals.terminal_tmux_clients,
                                session.attachedClients, session.attachedClients)).toArray(String[]::new), (dialog, index) -> {
                            var session = snapshot.sessions.get(index);
                            openGuestTmux(account, session);
                        });
                picker.setPositiveButton(R.string.console_tmux_new_session, (dialog, button) -> editName(title, "",
                        name -> openIntent(CommandConsoleActivity.createGuestTmuxIntent(activity, account, GuestTmux.Target.create(name)))))
                        .setNeutralButton(R.string.action_refresh, (dialog, button) -> guestTmux(account))
                        .setNegativeButton(android.R.string.cancel, null).show();
            }));
            loading.setOnDismissListener(ignored -> { try { request.close(); } catch (java.io.IOException ignoredError) { } });
        } catch (RuntimeException error) { loading.setMessage(ShellAccess.usefulMessage(error)); }
    }

    private void openGuestTmux(GuestEnvironmentCatalog.Account account, TmuxSessionProvider.Session selected) {
        var slot = queries.reserve();
        try {
            slot.attach(GuestTmux.list(activity, account, (catalog, error) -> {
                slot.close();
                if (queries.isClosed() || activity.isFinishing() || activity.isDestroyed()) return;
                if (error != null) { result(error); return; }
                var live = catalog.findSame(selected);
                if (live == null) {
                    result(new IllegalStateException("tmux session no longer exists")); return;
                }
                var client = ConsoleTerminalRegistry.observeGuestTmux(account, catalog).get(live.id);
                openIntent(client != null ? CommandConsoleActivity.attachIntent(activity, client)
                        : CommandConsoleActivity.createGuestTmuxIntent(activity, account, GuestTmux.Target.attach(live)));
            }));
        } catch (RuntimeException error) { slot.close(); result(error); }
    }

    private void actions(TerminalSessions.Item item) {
        final boolean connection = item.terminal() != null;
        final String[] choices = connection
                ? new String[]{activity.getString(R.string.action_rename), activity.getString(R.string.terminal_detach),
                    activity.getString(R.string.terminal_end_session)}
                : new String[]{activity.getString(R.string.action_rename), activity.getString(R.string.terminal_end_session)};
        UiDialogs.builder(activity).setTitle(title(item)).setItems(choices, (which, index) -> {
            if (index == 0) {
                String initial = item.tmux() != null ? item.tmux().name : item.terminal().userTitle.isEmpty()
                        ? item.terminal().sourceName : item.terminal().userTitle;
                editName(activity.getString(R.string.action_rename), initial, name -> {
                    if (item.tmux() != null) TmuxSessionProvider.rename(activity, item.tmux(), name, this::changed);
                    else { ConsoleTerminalRegistry.rename(item.terminal().id, name); load(); }
                });
            } else if (connection && index == 1) {
                ConsoleTerminalRegistry.hide(item.terminal().id); load();
            } else if (item.tmux() != null) {
                UiDialogs.builder(activity).setTitle(R.string.terminal_end_session)
                        .setMessage(activity.getString(R.string.terminal_end_tmux_confirm, title(item)))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.terminal_end_session,
                                (confirm, button) -> TmuxSessionProvider.end(activity, item.tmux(), this::changed)).show();
            } else confirmEnd(activity, item.terminal().id, this::load);
        }).show();
    }

    private void editName(String title, String value, java.util.function.Consumer<String> save) {
        final EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(64)});
        input.setText(value);
        input.selectAll();
        final LinearLayout container = new LinearLayout(activity);
        container.setPadding(dp(24), dp(8), dp(24), 0);
        container.addView(input, new LinearLayout.LayoutParams(-1, -2));
        final AlertDialog editor = UiDialogs.builder(activity).setTitle(title).setView(container)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null).create();
        editor.setOnShowListener(ignored -> editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try { save.accept(input.getText().toString()); editor.dismiss(); }
            catch (IllegalArgumentException error) { input.setError(ShellAccess.usefulMessage(error)); }
        }));
        editor.show();
        input.requestFocus();
    }

    private static void confirmEnd(Activity activity, String id, Runnable complete) {
        final var session = ConsoleTerminalRegistry.status(id);
        if (session == null) return;
        final boolean tmux = !session.tmuxSessionId.isEmpty();
        UiDialogs.builder(activity).setTitle(tmux ? R.string.terminal_detach : R.string.terminal_end_session)
                .setMessage(tmux ? R.string.terminal_detach_tmux_confirm : R.string.terminal_end_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(tmux ? R.string.terminal_detach : R.string.terminal_end_session, (dialog, which) -> {
                    ConsoleTerminalRegistry.close(id); complete.run();
                }).show();
    }

    private void result(Throwable error) {
        activity.runOnUiThread(() -> {
            if (error != null && !activity.isFinishing() && !activity.isDestroyed()) {
                Toast.makeText(activity, ShellAccess.usefulMessage(error), Toast.LENGTH_LONG).show();
            }
        });
    }

    private void changed(Throwable error) { result(error); activity.runOnUiThread(this::load); }
    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }

    private final class SessionsAdapter extends BaseAdapter {
        @Override public int getCount() { return items.size() + (dropdown == null ? 0 : 1); }
        @Override public Object getItem(int position) { return position < items.size() ? items.get(position) : null; }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            if (position == items.size()) {
                final TextView create = new TextView(activity);
                create.setText(R.string.terminal_new);
                create.setTextSize(16);
                create.setGravity(Gravity.CENTER_VERTICAL);
                create.setPadding(dp(24), dp(12), dp(24), dp(12));
                create.setMinHeight(dp(48));
                UiAppearance.text(create, UiColor.ACCENT);
                return create;
            }
            final var item = items.get(position);
            final LinearLayout row = new LinearLayout(activity);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(24), dp(8), dp(8), dp(8));
            final LinearLayout text = new LinearLayout(activity);
            text.setOrientation(LinearLayout.VERTICAL);
            var environment=item.terminal()==null ? null : ConsoleTerminalRegistry.environment(item.terminal().id);
            boolean current = item.isCurrent(currentTerminalId());
            String caption = (current ? "\u2713 " : "") + title(item);
            final TextView name;
            if (environment==null) { name=new TextView(activity); name.setText(caption); }
            else {
                var branded=new GuestEnvironmentLabel(activity); branded.bind(environment,caption,false); name=branded;
            }
            name.setTextSize(16); name.setSingleLine(true);
            name.setSelected(current);
            UiAppearance.text(name, current ? UiColor.ACCENT : UiColor.TEXT);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            text.addView(name);
            final TextView detail = new TextView(activity);
            detail.setTextSize(12); detail.setMaxLines(2);
            UiAppearance.text(detail, UiColor.MUTED);
            detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
            final String state = activity.getString(item.terminal() != null && item.terminal().taskId >= 0
                    ? R.string.terminal_window_open : R.string.terminal_window_closed);
            detail.setText(item.tmux() == null ? activity.getString(DesktopExecBackend.parse(item.terminal().backend).title()) + " | " + state + "\n" + item.terminal().workingDirectory
                    : "tmux | " + activity.getResources().getQuantityString(R.plurals.console_tmux_windows,
                            item.tmux().windows, item.tmux().windows) + "\n"
                            + activity.getResources().getQuantityString(R.plurals.terminal_tmux_clients,
                                    item.tmux().attachedClients, item.tmux().attachedClients) + " | " + state);
            text.addView(detail);
            row.addView(text, new LinearLayout.LayoutParams(0, dp(64), 1));
            final ImageButton more = new ImageButton(activity);
            more.setImageResource(R.drawable.ic_arrow_down);
            UiAppearance.imageStates(more, UiColor.TEXT);
            more.setContentDescription(activity.getString(R.string.terminal_session_actions, title(item)));
            more.setTooltipText(more.getContentDescription());
            more.setBackgroundColor(android.graphics.Color.TRANSPARENT);
            more.setOnClickListener(view -> actions(item));
            more.setFocusable(false);
            row.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));
            return row;
        }
    }
}
