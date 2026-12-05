package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;

/** Session controls only: selecting or closing this manager never acquires an output. */
public final class GraphicalSessionsActivity extends Activity {
    private GraphicalSessions.Session session;
    private boolean observing, refreshPending;
    private final Runnable refresh = () -> {
        refreshPending = false;
        if (observing && !isFinishing()) onChanged();
    };
    private final Runnable listener = () -> runOnUiThread(this::scheduleRefresh);
    private DesktopUiFactory ui;
    private Button sessions;
    private Button shellWorkspace;
    private TextView status;
    private ImageButton open, windows, execute, scale, stop, output;
    private LinearLayout activeSessions;

    static Intent createIntent(Context context) { return new Intent(context, GraphicalSessionsActivity.class); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        BuiltInWindowRegistry.register(this);
        DesktopTaskDescription.apply(this, R.string.graphics_title, R.drawable.ic_show_desktop);
        ui = new DesktopUiFactory(this);
        LinearLayout root = UiToolLayout.page(this, UiColor.BACKGROUND, true);
        sessions = ui.menuItem(R.string.graphics_sessions, UiColor.TEXT);
        sessions.setSingleLine(true);
        sessions.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sessions.setOnClickListener(v -> chooseSession());
        root.addView(sessions);
        root.addView(UiToolLayout.actions(createSessionControls()));
        status = new TextView(this);
        UiAppearance.text(status, UiColor.MUTED);
        status.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
        root.addView(status);
        shellWorkspace = ui.menuItem(R.string.graphics_shell_workspace, UiColor.TEXT);
        shellWorkspace.setOnClickListener(view -> chooseShellWorkspace());
        root.addView(shellWorkspace);
        activeSessions = UiToolLayout.column(this);
        root.addView(UiToolLayout.scroll(activeSessions, 840), new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        session = GraphicalSessions.find(state == null ? null : state.getString("session"));
    }

    @Override protected void onStart() {
        super.onStart();
        observing = true;
        GraphicalShells.listen(listener);
        GraphicalSessions.listen(listener);
        onChanged();
    }

    @Override protected void onStop() {
        observing = false;
        GraphicalShells.unlisten(listener);
        GraphicalSessions.unlisten(listener);
        sessions.removeCallbacks(refresh);
        refreshPending = false;
        super.onStop();
    }

    private void scheduleRefresh() {
        if (!observing || refreshPending || isFinishing()) return;
        refreshPending = true;
        sessions.postOnAnimation(refresh);
    }

    private LinearLayout createSessionControls() {
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        addAction(toolbar, R.drawable.ic_add, R.string.graphics_new_session, this::newSession);
        open = addAction(toolbar, R.drawable.ic_show_desktop, R.string.x11_open_session, () -> openWindow(0));
        windows = addAction(toolbar, R.drawable.ic_file_new_window, R.string.graphics_windows, this::chooseWindow);
        execute = addAction(toolbar, R.drawable.ic_play, R.string.x11_run_command, this::command);
        scale = addAction(toolbar, R.drawable.ic_quick_controls, R.string.app_presentation_scale,
                () -> { if (session != null) GraphicalScaleDialog.show(this, session); });
        output = addAction(toolbar, R.drawable.ic_phone_screen_off, R.string.graphics_offscreen, this::output);
        stop = addAction(toolbar, R.drawable.ic_close, R.string.graphics_stop_session, this::stop);
        return toolbar;
    }

    private ImageButton addAction(LinearLayout toolbar, int icon, int title, Runnable action) {
        ImageButton button = ui.menuIconButton(icon, title);
        button.setOnClickListener(v -> action.run());
        toolbar.addView(button, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(48)));
        return button;
    }

    private void select(GraphicalSessions.Session next) {
        if (session != null && next != null && session.id().equals(next.id())) return;
        if (session != null) session.unwatch(this);
        session = next;
        scheduleRefresh();
    }

    private void onChanged() {
        if (isDestroyed()) return;
        boolean ready = session != null && session.ready();
        sessions.setText(session == null ? getString(R.string.graphics_sessions) : session.name() + " / " + session.protocol());
        open.setEnabled(ready && session.desktop());
        windows.setEnabled(ready);
        execute.setEnabled(ready && session.canExecute());
        scale.setEnabled(ready);
        stop.setEnabled(session != null && !session.stopped());
        output.setEnabled(session != null && !session.stopped());
        shellWorkspace.setEnabled(ready && session.canIntegrateShell() && !session.offscreen().enabled());
        var shell = session == null ? null : GraphicalShells.state(session.id());
        shellWorkspace.setText(getString(R.string.graphics_shell_workspace) + ": "
                + (shell == null || shell.displayId() < 0 ? getString(R.string.graphics_shell_separate)
                : getString(R.string.graphics_shell_display, shell.displayId())));
        status.setText(session == null ? getString(R.string.graphics_no_session)
                : !session.error().isEmpty() ? session.error()
                : !session.offscreen().error().isEmpty() ? session.offscreen().error()
                : shell != null && !shell.error().isEmpty() ? shell.error() : sessionState(session));
        int index = 0;
        for (var item : GraphicalSessions.list()) {
            Button row = (Button) activeSessions.getChildAt(index++);
            if (row == null) {
                row = ui.menuItem(R.string.graphics_sessions, UiColor.TEXT);
                row.setSingleLine(false);
                row.setMaxLines(3);
                row.setMinHeight(ui.dp(64));
                activeSessions.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            if (!item.id().equals(row.getTag())) {
                row.setTag(item.id());
                row.setOnClickListener(view -> select(item));
            }
            String text = item.name() + " / " + item.protocol() + "\n" + sessionState(item);
            if (!text.contentEquals(row.getText())) row.setText(text);
        }
        if (index < activeSessions.getChildCount())
            activeSessions.removeViews(index, activeSessions.getChildCount() - index);
    }

    private String sessionState(GraphicalSessions.Session item) {
        if (item.shutdown().requested()) return getString(R.string.graphics_closing);
        if (item.offscreen().enabled()) return getString(R.string.graphics_offscreen) + " / " + item.state();
        int count = item.presentation().liveWindowCount();
        return (count == 0 ? getString(R.string.terminal_window_closed)
                : getString(R.string.graphics_windows) + ": " + count) + " / " + item.state();
    }

    private void stop() {
        var selected = session;
        if (selected == null) return;
        boolean cancel = selected.shutdown().requested();
        UiDialogs.builder(this).setTitle(R.string.graphics_stop_session).setMessage(selected.name())
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(cancel ? R.string.graphics_cancel_close : R.string.graphics_close_normally,
                        (dialog, which) -> {
                            try { if (cancel) selected.cancelClose(); else selected.requestClose(); }
                            catch (RuntimeException error) { showError(error); }
                        })
                .setNeutralButton(R.string.task_manager_force_stop, (dialog, which) ->
                        UiDialogs.builder(this).setTitle(R.string.graphics_stop_session)
                                .setMessage(R.string.graphics_force_stop_session)
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(R.string.task_manager_force_stop, (confirm, choice) -> selected.close()).show()).show();
    }

    private void output() {
        var selected = session;
        if (selected == null) return;
        LinearLayout fields = UiToolLayout.column(this);
        EditText width = field(fields, R.string.graphics_output_width);
        EditText height = field(fields, R.string.graphics_output_height);
        width.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        height.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        var current = selected.offscreen().size();
        width.setText(Integer.toString(current == null ? 1280 : current.width()));
        height.setText(Integer.toString(current == null ? 720 : current.height()));
        AlertDialog dialog = UiDialogs.builder(this).setTitle(R.string.graphics_offscreen).setView(fields)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.graphics_detach_output, (ignored, which) -> selected.setOffscreen(null))
                .setPositiveButton(android.R.string.ok, null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                selected.setOffscreen(new HostedOffscreen.Size(Integer.parseInt(width.getText().toString()), Integer.parseInt(height.getText().toString())));
                dialog.dismiss();
            } catch (RuntimeException error) { showError(error); }
        }));
        dialog.show();
    }

    private void chooseShellWorkspace() {
        var selected = session;
        if (selected == null) return;
        var items = DesktopRuntimeBridge.getWorkspaces().stream().filter(DesktopSessionSnapshot::hasHost).toList();
        var labels = new String[items.size() + 1];
        labels[0] = getString(R.string.graphics_shell_separate);
        int current = 0;
        String id = GraphicalShells.state(selected.id()).workspaceId();
        for (int i = 0; i < items.size(); i++) {
            labels[i + 1] = getString(R.string.graphics_shell_display, items.get(i).activeWorkspaceDisplayId());
            if (items.get(i).workspace().id.equals(id)) current = i + 1;
        }
        UiDialogs.builder(this).setTitle(R.string.graphics_shell_workspace)
                .setSingleChoiceItems(labels, current, (dialog, which) -> {
                    try { GraphicalShells.select(selected, which == 0 ? "" : items.get(which - 1).workspace().id); }
                    catch (RuntimeException error) { showError(error); }
                    dialog.dismiss();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) scheduleRefresh();
    }

    private void chooseSession() {
        List<GraphicalSessions.Session> items = GraphicalSessions.list();
        String[] labels = items.stream().map(item -> item.name() + " / " + item.protocol() + " / " + sessionState(item)).toArray(String[]::new);
        UiDialogs.builder(this).setTitle(R.string.graphics_sessions).setItems(labels, (dialog, which) -> {
            select(items.get(which));
        }).setPositiveButton(R.string.graphics_new_session, (dialog, which) -> newSession())
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void chooseWindow() {
        if (session == null) return;
        List<GraphicalSessions.Window> windows = session.windows();
        String[] labels = windows.stream().map(item -> item.title().isBlank()
                ? session.protocol() + " " + Long.toUnsignedString(item.id()) : item.title()).toArray(String[]::new);
        UiDialogs.builder(this).setTitle(R.string.graphics_windows).setItems(labels, (dialog, which) -> {
            openWindow(windows.get(which).id());
        }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void openWindow(long id) {
        if (session == null) return;
        try { ToolApplications.openSibling(this, session.windowIntent(this, id), error -> { if (error != null) showError(error); }); }
        catch (RuntimeException error) { showError(error); }
    }

    private EditText field(LinearLayout parent, int hint) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setSingleLine(true);
        parent.addView(field, new LinearLayout.LayoutParams(-1, -2));
        return field;
    }

    private void newSession() {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        EditText name = field(fields, R.string.x11_session_name);
        EditText command = field(fields, R.string.x11_command_optional);
        android.widget.Spinner protocol = new android.widget.Spinner(this);
        UiChoiceAdapter.bind(protocol, new String[]{"X11", "Wayland"});
        fields.addView(protocol);
        android.widget.CheckBox desktop = new android.widget.CheckBox(this);
        desktop.setText(R.string.graphics_nested_desktop);
        fields.addView(desktop);
        android.widget.CheckBox offscreen = new android.widget.CheckBox(this);
        offscreen.setText(R.string.graphics_offscreen);
        fields.addView(offscreen);
        protocol.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                desktop.setVisibility(position == 1 ? android.view.View.VISIBLE : android.view.View.GONE);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        android.widget.Spinner backend = new android.widget.Spinner(this);
        var executors = List.of(DesktopExecBackend.APP, DesktopExecBackend.SHELL, DesktopExecBackend.TERMUX);
        UiChoiceAdapter.bind(backend, executors.stream().map(item -> getString(item.title())).toList());
        fields.addView(backend);
        LinearLayout keyboardFields = UiToolLayout.column(this);
        fields.addView(keyboardFields);
        TextView label = new TextView(this);
        label.setText(R.string.x11_keyboard_directory);
        keyboardFields.addView(label);
        EditText keyboard = field(keyboardFields, R.string.graphics_keyboard_hint);
        keyboard.setId(android.view.View.generateViewId());
        label.setLabelFor(keyboard.getId());
        backend.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                keyboardFields.setVisibility(executors.get(position) == DesktopExecBackend.TERMUX ? android.view.View.GONE : android.view.View.VISIBLE);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        AlertDialog dialog = UiDialogs.builder(this).setTitle(R.string.graphics_new_session).setView(UiToolLayout.scroll(fields, 640))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.x11_start, null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
                    try {
                        var executor = executors.get(backend.getSelectedItemPosition());
                        String source;
                        try {
                            source = HostedKeyboardSource.normalize(
                                    executor == DesktopExecBackend.TERMUX ? "" : keyboard.getText().toString());
                        } catch (IllegalArgumentException invalid) {
                            keyboard.requestFocus();
                            keyboard.setError(invalid.getMessage());
                            return;
                        }
                        if (DesktopExecRunner.prepareBackend(this, executor) != DesktopExecRunner.StartResult.STARTED) return;
                        var selectedProtocol = protocol.getSelectedItemPosition() == 0
                                ? GraphicalProtocol.X11 : GraphicalProtocol.WAYLAND;
                        select(GraphicalSessions.start(this, selectedProtocol, name.getText().toString().isBlank()
                                ? protocol.getSelectedItem().toString() : name.getText().toString(),
                                command.getText().toString(), "", executor, source, desktop.isChecked()));
                        if (offscreen.isChecked()) session.setOffscreen(new HostedOffscreen.Size(1280, 720));
                        else if (session.desktop()) openWindow(0);
                        else session.watch(this);
                        dialog.dismiss();
                    } catch (RuntimeException error) { showError(error); }
                }));
        dialog.show();
    }

    private void command() {
        if (session == null) return;
        EditText command = new EditText(this);
        command.setSingleLine(true);
        command.setHint(R.string.x11_run_command);
        GraphicalSessions.Session selected = session;
        UiDialogs.builder(this).setTitle(R.string.x11_run_command).setView(command)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.x11_start, (dialog, which) -> {
                    try { selected.execute(command.getText().toString(), ""); }
                    catch (RuntimeException error) { showError(error); }
                }).show();
    }

    private void showError(Throwable error) {
        if (isFinishing() || isDestroyed()) return;
        UiDialogs.builder(this).setMessage(ShellAccess.usefulMessage(error))
                .setPositiveButton(android.R.string.ok, null).show();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (session != null) state.putString("session", session.id());
    }

    @Override public void onDestroy() {
        if (session != null) session.unwatch(this);
        BuiltInWindowRegistry.unregister(this);
        super.onDestroy();
    }
}
