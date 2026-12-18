package io.github.mekhontsev.magicdesk.guestapp;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

final class CapsuleLaunchDialog {
    private CapsuleLaunchDialog() {}

    static AlertDialog show(Activity activity) {
        var saved = CapsuleLaunch.read(activity);
        var scroll = new ScrollView(activity);
        var form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        form.setPadding(pad, pad / 2, pad, pad / 2);
        scroll.addView(form);
        var modes = new RadioGroup(activity);
        form.addView(modes);
        for (var mode : CapsuleLaunch.Mode.values()) {
            add(modes, mode, activity.getString(switch (mode) {
                case TERMINAL -> R.string.capsule_terminal;
                case DESKTOP -> R.string.capsule_desktop;
                case APPLICATION -> R.string.capsule_application;
            }), mode == saved.mode());
        }
        var protocols = new RadioGroup(activity);
        protocols.setOrientation(LinearLayout.HORIZONTAL);
        add(protocols, "x11", "X11", !"wayland".equals(saved.protocol()));
        add(protocols, "wayland", "Wayland", "wayland".equals(saved.protocol()));
        form.addView(protocols);
        var command = new EditText(activity);
        command.setSingleLine();
        command.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        command.setText(saved.command());
        form.addView(command);
        var note = new TextView(activity);
        note.setText(R.string.capsule_launch_scope);
        form.addView(note);
        Runnable refresh = () -> {
            var mode = (CapsuleLaunch.Mode) selected(modes);
            int visibility = mode == CapsuleLaunch.Mode.TERMINAL ? View.GONE : View.VISIBLE;
            protocols.setVisibility(visibility);
            command.setVisibility(visibility);
            note.setVisibility(visibility);
            command.setHint(mode == CapsuleLaunch.Mode.APPLICATION ? "firefox" :
                    "wayland".equals(selected(protocols)) ? "startplasma-wayland" : "startxfce4");
        };
        modes.setOnCheckedChangeListener((group, id) -> refresh.run());
        protocols.setOnCheckedChangeListener((group, id) -> refresh.run());
        refresh.run();
        var dialog = new AlertDialog.Builder(activity).setTitle(R.string.capsule_startup).setView(scroll)
                .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                new CapsuleLaunch((CapsuleLaunch.Mode) selected(modes), (String) selected(protocols),
                        command.getText().toString()).save(activity);
                dialog.dismiss();
                activity.invalidateOptionsMenu();
            } catch (IllegalArgumentException invalid) { command.setError(activity.getString(R.string.capsule_command)); }
        });
        return dialog;
    }

    private static Object selected(RadioGroup group) { return group.findViewById(group.getCheckedRadioButtonId()).getTag(); }

    private static void add(RadioGroup group, Object tag, String label, boolean checked) {
        var option = new RadioButton(group.getContext());
        option.setId(View.generateViewId());
        option.setTag(tag);
        option.setText(label);
        group.addView(option);
        if (checked) group.check(option.getId());
    }
}
