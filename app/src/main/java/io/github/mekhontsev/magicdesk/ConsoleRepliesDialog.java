package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.Gravity;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.UUID;
import java.util.function.BooleanSupplier;

final class ConsoleRepliesDialog {
    private final Activity activity;
    private final ConsoleTerminalSession session;
    private final TmuxReplyTarget target;
    private final BooleanSupplier current;
    private final ConsoleAutoReplies owner;
    private final LinearLayout list;

    ConsoleRepliesDialog(Activity activity, ConsoleTerminalSession session, TmuxReplyTarget target,
            BooleanSupplier current) {
        this.activity = activity;
        this.session = session;
        this.target = target;
        this.current = current;
        owner = ConsoleAutoReplies.get(activity);
        list = column();
    }

    void show() {
        var dialog = UiDialogs.builder(activity).setTitle(R.string.console_replies).setView(scroll(list))
                .setPositiveButton(R.string.setup_action_done, null)
                .setNeutralButton(R.string.console_replies_add, null).create();
        Runnable refresh = () -> {
            if (current.getAsBoolean() && session.isReady()) populate();
            else dialog.dismiss();
        };
        owner.observe(refresh);
        dialog.setOnDismissListener(d -> owner.forget(refresh));
        populate();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> edit(null));
    }

    private void populate() {
        list.removeAllViews();
        var selected = owner.find(session, target);
        if (target != null) pane(target, selected, false);
        label(list, R.string.console_replies_hint);
        for (var rule : owner.rules()) {
            var row = row();
            var check = new CheckBox(activity);
            check.setText(rule.expression());
            check.setChecked(selected != null && selected.enabled(rule.id()));
            check.setOnCheckedChangeListener((v, enabled) -> {
                if (current.getAsBoolean()) owner.enable(session, target, rule.id(), enabled);
            });
            row.addView(check, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(UiDialogs.iconButton(activity, R.drawable.ic_settings, R.string.console_replies_edit,
                    v -> edit(rule)));
        }
        boolean other = false;
        for (var binding : owner.bindings()) {
            if (binding.target == null || binding == selected) continue;
            if (!other) label(list, R.string.console_replies_other);
            other = true;
            pane(binding.target, binding, true);
        }
    }

    private void pane(TmuxReplyTarget pane, ConsoleAutoReplies.Binding binding, boolean other) {
        var row = row();
        var name = new TextView(activity);
        String label = activity.getString(pane.backend().title()) + " · ";
        if (pane.guest() != null) label += pane.guest().entry().name() + " · " + pane.guest().user() + " · ";
        label += "tmux " + pane.address().session() + " / " + pane.address().pane();
        if (binding != null) label += " · " + activity.getString(binding.ready() ? R.string.network_status_connected
                : binding.connecting() ? R.string.console_replies_connecting : R.string.state_unavailable);
        name.setText(label);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        if (binding == null) return;
        if (!binding.ready() && !binding.connecting()) {
            var retry = new android.widget.Button(activity);
            retry.setText(R.string.linux_install_retry);
            retry.setOnClickListener(v -> binding.retry());
            row.addView(retry);
        }
        if (other) row.addView(UiDialogs.iconButton(activity, R.drawable.ic_close, R.string.console_replies_stop,
                v -> owner.disable(binding)));
    }

    private void edit(TerminalReplies.Rule original) {
        var fields = column();
        label(fields, R.string.console_replies_pattern);
        var pattern = new EditText(activity);
        pattern.setSingleLine(true);
        pattern.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        fields.addView(pattern);
        label(fields, R.string.console_replies_text);
        var text = new EditText(activity);
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        text.setGravity(Gravity.TOP | Gravity.START);
        text.setMinLines(2);
        text.setMaxLines(6);
        text.setHint("abc{enter}{pause:3}{up:2}{enter}");
        fields.addView(text);
        var keys = new LinearLayout(activity);
        keys.setGravity(Gravity.CENTER_VERTICAL);
        for (var token : new String[]{ReplySequence.Key.ENTER.token(), ReplySequence.PAUSE}) {
            var button = new android.widget.Button(activity, null, android.R.attr.borderlessButtonStyle);
            button.setAllCaps(false);
            button.setText(token);
            button.setOnClickListener(v -> insert(text, token));
            keys.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        }
        keys.addView(UiDialogs.iconButton(activity, R.drawable.ic_more, R.string.console_more_actions,
                anchor -> showKeys(anchor, text)));
        fields.addView(keys);
        var builder = UiDialogs.builder(activity).setView(scroll(fields))
                .setTitle(original == null ? R.string.console_replies_add : R.string.console_replies_edit)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.desktop_share_save_action, null);
        if (original != null) {
            pattern.setText(original.expression());
            text.setText(original.reply().source);
            builder.setNeutralButton(R.string.action_delete, null);
        }
        var dialog = builder.show();
        if (original != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v ->
                UiDialogs.builder(activity).setMessage(R.string.console_replies_delete)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.action_delete, (d, w) -> {
                            owner.delete(original.id());
                            dialog.dismiss();
                        }).show());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String reply = text.getText().toString().replace("\r\n", "\n").replace('\r', '\n');
            ReplySequence sequence;
            try { sequence = new ReplySequence(reply); }
            catch (IllegalArgumentException invalid) {
                text.requestFocus();
                text.setError(ReplySequence.tooLong(reply)
                        ? activity.getString(R.string.console_replies_too_long, ReplySequence.MAX_BYTES)
                        : activity.getString(R.string.console_replies_invalid_text));
                return;
            }
            TerminalReplies.Rule rule;
            try {
                rule = new TerminalReplies.Rule(original == null ? UUID.randomUUID().toString() : original.id(),
                        pattern.getText().toString(), sequence);
            } catch (IllegalArgumentException | com.google.re2j.PatternSyntaxException invalid) {
                pattern.requestFocus();
                pattern.setError(activity.getString(R.string.console_replies_invalid));
                return;
            }
            owner.put(rule);
            dialog.dismiss();
        });
    }

    private void showKeys(android.view.View anchor, EditText text) {
        var menu = new android.widget.PopupMenu(activity, anchor);
        for (var key : ReplySequence.Key.values())
            if (key != ReplySequence.Key.ENTER) menu.getMenu().add(key.token());
        menu.getMenu().add("{ctrl+c}");
        var ctrl = menu.getMenu().addSubMenu("Ctrl + …");
        for (char c = 'a'; c <= 'z'; c++) ctrl.add("{ctrl+" + c + "}");
        menu.setOnMenuItemClickListener(item -> {
            if (item.hasSubMenu()) return false;
            insert(text, item.getTitle().toString());
            return true;
        });
        menu.show();
    }

    private static void insert(EditText text, String token) {
        int a = text.getSelectionStart(), b = text.getSelectionEnd();
        int start = Math.min(a, b);
        if (start < 0) start = a = b = text.length();
        text.requestFocus();
        text.getText().replace(start, Math.max(a, b), token);
        text.setSelection(start + token.length());
    }

    private LinearLayout column() {
        var column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        column.setPadding(pad, 0, pad, 0);
        return column;
    }

    private LinearLayout row() {
        var row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        list.addView(row);
        return row;
    }

    private void label(LinearLayout parent, int id) {
        var label = new TextView(activity);
        label.setText(id);
        parent.addView(label);
    }

    private ScrollView scroll(LinearLayout content) {
        var scroll = new ScrollView(activity);
        scroll.addView(content);
        return scroll;
    }
}
