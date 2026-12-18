package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Toast;
import java.util.ArrayList;

/** A Linux package name selects a candidate, never an intent, display or permission. */
final class AndroidWindowConsent implements WaylandSessions.Listener {
    private final AndroidWindowPeer peer;
    private final Runnable changed = this::refresh;
    private final AndroidWindowService service;
    private final AndroidWindowCatalog catalog = new AndroidWindowCatalog();
    private HostedWindowPresentation presentation;
    private WaylandSessions.Session wayland;
    private AlertDialog dialog;
    private Object drop;
    private boolean accepted, ended;
    private int output = -1;
    private boolean focused;

    AndroidWindowConsent(AndroidWindowPeer peer, AndroidWindowService service) {
        this.peer = peer;
        this.service = service;
    }

    void publish(android.content.Context context) {
        if (!ended) catalog.load(context, peer::publish);
    }

    String sessionId() { return service.graphicsId; }

    // A display connection never grants access to the server owner's file namespace.
    boolean canTransferFiles() { return service.callerPackage == null; }

    private String identify(String message) {
        return service.callerPackage == null ? message : service.callerPackage + "\n\n" + message;
    }

    @Override public void changed() { }
    @Override public void clipboardChanged(AndroidContentPayload content) {
        if (!ended && focused) peer.clipboardChanged(content);
    }

    void confirmDrop(Object token, AppItem app, String preview, java.util.function.Consumer<Boolean> result) {
        confirmDrop(token, app, R.string.linux_window_drop, preview, result);
    }

    void confirmDrop(Object token, AppItem app, int title, String preview, java.util.function.Consumer<Boolean> result) {
        var host = visible();
        if (ended || host == null || !host.hasWindowFocus() || dialog != null) {
            result.accept(false);
            return;
        }
        drop = token;
        int length = Math.min(256, preview.length());
        String sample = preview.substring(0, length) + (length < preview.length() ? "…" : "");
        var prompt = UiDialogs.builder(host).setTitle(host.getString(title, app.label))
                .setMessage(identify(sample)).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, which) -> {
                    if (drop != token || ended || host != visible()
                            || !dialog.getWindow().getDecorView().hasWindowFocus()) return;
                    drop = null;
                    result.accept(true);
                }).create();
        prompt.setOwnerActivity(host);
        prompt.setOnDismissListener(ignored -> {
            if (dialog == prompt) dialog = null;
            if (drop == token) { drop = null; result.accept(false); }
        });
        dialog = prompt;
        prompt.show();
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    void dismissDrop(Object token) {
        if (drop == token && dialog != null) dialog.dismiss();
    }

    void rejectedDrop(AppItem app) {
        var host = visible();
        if (host != null) Toast.makeText(host, host.getString(R.string.linux_window_rejected, app.label),
                Toast.LENGTH_SHORT).show();
    }

    void request(String packageName) {
        if (ended) return;
        var session = GraphicalSessions.find(sessionId());
        if (!AndroidWindowService.supports(session) || !session.ready()) { peer.cancel(); return; }
        presentation = session.presentation();
        var host = visible();
        if (host == null || !host.hasWindowFocus()) { peer.cancel(); return; }
        if (!ShellAccess.isReady()) {
            Toast.makeText(host, R.string.linux_shell_required, Toast.LENGTH_LONG).show();
            peer.cancel();
            return;
        }
        presentation.watchViewer(changed);
        catalog.load(host, apps -> choose(apps, packageName));
    }

    HostedViewerActivity visible() {
        var host = presentation == null ? null : presentation.requestHost();
        return host instanceof HostedViewerActivity viewer && viewer.viewerVisible() ? viewer : null;
    }

    private void refresh() {
        var host = visible();
        if (drop != null && dialog != null && dialog.getOwnerActivity() != host) dialog.dismiss();
        if (!accepted) {
            if (host == null || dialog != null && dialog.getOwnerActivity() != host) peer.cancel();
            return;
        }
        int next = host == null ? -1 : host.getDisplay().getDisplayId();
        boolean focus = host != null && host.hasWindowFocus();
        if (next == output && focus == focused) return;
        output = next;
        focused = focus;
        peer.output(output, focus);
    }

    private void choose(java.util.List<AppItem> apps, String packageName) {
        var host = visible();
        if (host == null || !host.hasWindowFocus()) { peer.cancel(); return; }
        if (!packageName.isEmpty()) {
            for (var app : apps) {
                if (!app.packageName.equals(packageName)) continue;
                peer.select(host.getApplicationContext(), app);
                return;
            }
            Toast.makeText(host, R.string.linux_window_unavailable, Toast.LENGTH_SHORT).show();
            peer.cancel();
            return;
        }
        if (apps.isEmpty()) { peer.cancel(); return; }
        var body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        int inset = new DesktopUiFactory(host).dp(16);
        body.setPadding(inset, 0, inset, 0);
        var search = new EditText(host);
        search.setSingleLine(true);
        search.setHint(R.string.search_phone_apps_hint);
        body.addView(search);
        var list = new ListView(host);
        body.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        var filtered = new ArrayList<>(apps);
        var labels = new ArrayAdapter<String>(host, android.R.layout.simple_list_item_1, new ArrayList<>());
        list.setAdapter(labels);
        Runnable filter = () -> {
            String query = search.getText().toString().strip().toLowerCase(java.util.Locale.ROOT);
            filtered.clear();
            labels.setNotifyOnChange(false);
            labels.clear();
            for (var app : apps) {
                if (!query.isEmpty() && !app.label.toLowerCase(java.util.Locale.ROOT).contains(query)
                        && !app.packageName.contains(query)) continue;
                filtered.add(app);
                labels.add(app.label);
            }
            labels.notifyDataSetChanged();
        };
        filter.run();
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { filter.run(); }
            public void afterTextChanged(android.text.Editable s) { }
        });
        dialog = UiDialogs.builder(host).setTitle(R.string.linux_window_choose)
                .setView(body).setNegativeButton(android.R.string.cancel, null).create();
        dialog.setOwnerActivity(host);
        dialog.setOnDismissListener(ignored -> { if (!ended && !accepted && dialog == ignored) peer.cancel(); });
        list.setOnItemClickListener((parent, view, position, rowId) -> {
            list.setEnabled(false);
            peer.select(host.getApplicationContext(), filtered.get(position));
        });
        dialog.show();
    }

    void confirm(AndroidWindowTarget target) {
        var host = visible();
        if (ended || host == null || !ShellAccess.isReady() || (dialog == null ? !host.hasWindowFocus()
                : !dialog.isShowing() || !dialog.getWindow().getDecorView().hasWindowFocus())) {
            peer.cancel();
            return;
        }
        if (service.allowed(target)) {
            accept(target);
            if (dialog != null) dialog.dismiss();
            return;
        }
        var app = target.app();
        boolean moving = target.task() != null;
        var first = dialog;
        var remember = new CheckBox(host);
        remember.setText(R.string.linux_window_remember);
        remember.setFilterTouchesWhenObscured(true);
        var builder = UiDialogs.builder(host).setTitle(R.string.linux_window_choose)
                .setMessage(identify(host.getString(moving ? R.string.linux_window_transfer : R.string.linux_window_consent,
                        app.label, app.packageName)))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(moving ? R.string.linux_window_move : R.string.linux_window_allow, (d, which) -> {
                    if (ended || host != visible() || !dialog.getWindow().getDecorView().hasWindowFocus()) return;
                    if (!moving && remember.isChecked()) service.remember(target);
                    accept(target);
                });
        if (!moving) builder.setView(remember);
        dialog = builder.create();
        dialog.setOwnerActivity(host);
        if (first != null) first.dismiss();
        dialog.setOnDismissListener(ignored -> {
            dialog = null;
            if (!accepted && !ended) peer.cancel();
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    private void accept(AndroidWindowTarget target) {
        accepted = true;
        wayland = WaylandSessions.find(sessionId());
        if (wayland != null) wayland.listen(this);
        peer.granted(target);
        refresh();
    }

    void finish(Throwable failure) {
        ended = true;
        if (wayland != null) wayland.unlisten(this);
        catalog.cancel();
        if (presentation != null) presentation.unwatchViewer(changed);
        if (dialog != null) { dialog.dismiss(); dialog = null; }
        var host = visible();
        if (failure != null && host != null)
            Toast.makeText(host, host.getString(R.string.linux_window_error, ShellAccess.usefulMessage(failure)),
                    Toast.LENGTH_LONG).show();
        presentation = null;
    }
}
