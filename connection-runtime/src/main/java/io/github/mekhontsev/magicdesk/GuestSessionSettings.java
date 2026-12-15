package io.github.mekhontsev.magicdesk;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.mekhontsev.magicdesk.connections.R;

/** Android launch policy, not part of the Linux store or its backup. */
public final class GuestSessionSettings {
    private final SharedPreferences preferences;
    private final String key;

    public GuestSessionSettings(Context context, String key) {
        this.preferences = context.getSharedPreferences("guest_session_options", Context.MODE_PRIVATE);
        this.key = key;
    }

    private GuestSessionOptions read() {
        var mode = !preferences.contains(key + ":boot") ? GuestSessionOptions.Services.INHERIT
                : preferences.getBoolean(key + ":boot", false) ? GuestSessionOptions.Services.START
                : GuestSessionOptions.Services.DIRECT;
        return new GuestSessionOptions(preferences.getString(key + ":user", ""), mode);
    }

    public GuestSessionOptions resolve(GuestSessionOptions parent) {
        return read().over(parent);
    }

    public GuestSessionOptions defaults() {
        return resolve(GuestSessionOptions.DIRECT);
    }

    public void selectUser(String account) {
        String user = GuestSessionOptions.account(account);
        if (user.isEmpty()) throw new IllegalArgumentException("Expected a Linux account");
        preferences.edit().putString(key + ":user", user).apply();
    }

    private void save(GuestSessionOptions value) {
        var edit = preferences.edit();
        if (value.user().isEmpty()) edit.remove(key + ":user"); else edit.putString(key + ":user", value.user());
        if (value.services() == GuestSessionOptions.Services.INHERIT) edit.remove(key + ":boot");
        else edit.putBoolean(key + ":boot", value.boot());
        edit.apply();
    }

    public void showDefaults(AlertDialog.Builder builder) {
        show(builder, null);
    }

    public void show(AlertDialog.Builder builder, GuestSessionOptions parent) {
        var context = builder.getContext();
        var current = read();
        var scroll = new ScrollView(context);
        var form = new LinearLayout(context);
        scroll.addView(form);
        form.setOrientation(LinearLayout.VERTICAL);
        int dp = Math.round(20 * context.getResources().getDisplayMetrics().density);
        form.setPadding(dp, dp / 2, dp, dp / 2);
        var user = new EditText(context);
        user.setId(View.generateViewId());
        user.setSingleLine();
        user.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        user.setText(current.user());
        user.setHint(parent == null || parent.user().isEmpty() ? context.getString(R.string.session_image_user)
                : context.getString(R.string.session_inherit, parent.user()));
        var label = new TextView(context);
        label.setText(R.string.session_user);
        label.setLabelFor(user.getId());
        form.addView(label);
        form.addView(user);
        java.util.function.Supplier<GuestSessionOptions.Services> choice;
        if (parent == null) {
            var boot = new CheckBox(context);
            boot.setText(R.string.session_start);
            boot.setChecked(current.services() == GuestSessionOptions.Services.START);
            form.addView(boot);
            choice = () -> boot.isChecked() ? GuestSessionOptions.Services.START : GuestSessionOptions.Services.INHERIT;
        } else {
            var group = new RadioGroup(context);
            for (var option : GuestSessionOptions.Services.values()) {
                var radio = new RadioButton(context);
                radio.setId(View.generateViewId());
                radio.setTag(option);
                radio.setText(switch (option) {
                    case INHERIT -> context.getString(R.string.session_inherit, context.getString(
                            parent.boot() ? R.string.session_start : R.string.session_direct));
                    case START -> context.getString(R.string.session_start);
                    case DIRECT -> context.getString(R.string.session_direct);
                });
                group.addView(radio);
                if (option == current.services()) group.check(radio.getId());
            }
            form.addView(group);
            choice = () -> (GuestSessionOptions.Services) group.findViewById(group.getCheckedRadioButtonId()).getTag();
        }
        var dialog = builder.setView(scroll).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                save(new GuestSessionOptions(user.getText().toString(), choice.get()));
                dialog.dismiss();
            } catch (IllegalArgumentException invalid) { user.setError(context.getString(R.string.session_invalid_user)); }
        }));
        dialog.show();
    }
}
