package io.github.mekhontsev.magicdesk;

import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import io.github.mekhontsev.magicdesk.connections.R;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** Saved visibility is per environment. Permission to open a particular attachment belongs to the APK. */
public final class UsbSettings {
    private static final String ALL = "*";
    private UsbSettings() { }

    public static boolean supported(Context context) {
        return context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("guest-usb", Context.MODE_PRIVATE);
    }

    public static Set<String> scopes(Context context) {
        return preferences(context).getAll().keySet();
    }

    static Set<String> selection(Context context, String scope) {
        return preferences(context).getStringSet(scope, Set.of());
    }

    public static boolean enabled(Context context, String scope) {
        return preferences(context).contains(scope);
    }

    private static String model(UsbDevice device) {
        return String.format(Locale.ROOT, "%04x:%04x", device.getVendorId(), device.getProductId());
    }

    static boolean includes(Set<String> models, UsbDevice device) {
        return models.contains(ALL) || models.contains(model(device));
    }

    static void select(Set<String> selection, String key, boolean on) {
        if (!on) { selection.remove(key); return; }
        if (ALL.equals(key)) selection.clear();
        else selection.remove(ALL);
        selection.add(key);
    }

    public static void show(AlertDialog.Builder builder, String scope, Runnable changed) {
        var context = builder.getContext();
        var app = context.getApplicationContext();
        var manager = app.getSystemService(UsbManager.class);
        var saved = selection(app, scope);
        var devices = List.copyOf(manager.getDeviceList().values());
        var models = new TreeMap<String, String>();
        for (var key : saved) if (!key.equals(ALL)) models.put(key, key);
        for (var device : devices) {
            String key = model(device), name = device.getProductName();
            models.put(key, name == null || name.isBlank() ? key : name + " (" + key + ")");
        }
        var keys = new ArrayList<>(models.keySet());
        keys.add(0, ALL);
        String[] labels = new String[keys.size()];
        var selected = new HashSet<>(saved);
        for (int i = 0; i < keys.size(); ++i) {
            String key = keys.get(i);
            labels[i] = i == 0 ? context.getString(R.string.usb_all_authorized)
                    : context.getString(R.string.usb_model, models.get(key));
        }
        builder.setTitle(R.string.usb_title).setNegativeButton(android.R.string.cancel, null);
        // AlertDialog replays its initial checked array when recycling rows.
        // Keep one source of truth even when a click changes other rows.
        builder.setMultiChoiceItems(labels, null, (dialog, position, on) -> {
            select(selected, keys.get(position), on);
            var list = ((AlertDialog)dialog).getListView();
            for (int i = 0; i < keys.size(); ++i) {
                boolean value = selected.contains(keys.get(i));
                if (value != list.isItemChecked(i)) list.setItemChecked(i, value);
            }
        });
        builder.setPositiveButton(android.R.string.ok, (dialog, which) -> {
            if (!saved.equals(selected)) {
                var edit = preferences(app).edit();
                if (selected.isEmpty()) edit.remove(scope);
                else edit.putStringSet(scope, selected);
                edit.apply();
                changed.run();
                Toast.makeText(app, R.string.usb_next, Toast.LENGTH_SHORT).show();
            }
            if (!selected.isEmpty() && !selected.contains(ALL))
                request(app, devices.stream().filter(d -> includes(selected, d)).toList());
        });

        // Grant independently of the saved filter, including while a desktop is running.
        var missing = devices.stream().filter(d -> !manager.hasPermission(d)).toList();
        if (!missing.isEmpty()) builder.setNeutralButton(R.string.usb_allow, null);
        var dialog = builder.show();
        for (int i = 0; i < keys.size(); ++i)
            if (selected.contains(keys.get(i))) dialog.getListView().setItemChecked(i, true);
        if (!missing.isEmpty()) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            String[] choices = missing.stream().map(d -> models.get(model(d)) + "\n" + d.getDeviceName())
                    .toArray(String[]::new);
            new AlertDialog.Builder(context).setTitle(R.string.usb_allow)
                    .setItems(choices, (picker, index) -> request(app, List.of(missing.get(index))))
                    .setNegativeButton(android.R.string.cancel, null).show();
        });
    }

    private static void request(Context app, List<UsbDevice> devices) {
        var manager = app.getSystemService(UsbManager.class);
        if (devices.stream().allMatch(manager::hasPermission)) return;
        new Grant(app, manager, devices).start();
    }

    private static final class Grant extends BroadcastReceiver {
        final Context app;
        final UsbManager manager;
        final List<UsbDevice> selected;
        final String action = "usb.grant." + UUID.randomUUID();
        final Handler main = new Handler(Looper.getMainLooper());
        final Runnable expire = () -> finish(false);
        int next;
        PendingIntent callback;
        boolean done;

        Grant(Context app, UsbManager manager, List<UsbDevice> selected) {
            this.app = app;
            this.manager = manager;
            this.selected = selected;
        }

        void start() {
            var filter = new IntentFilter(action);
            filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
            app.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED);
            advance();
        }

        private void advance() {
            if (done) return;
            main.removeCallbacks(expire);
            try {
                while (next < selected.size()) {
                    UsbDevice device = selected.get(next);
                    if (!manager.hasPermission(device)) {
                        if (callback != null) { finish(false); return; }
                        callback = PendingIntent.getBroadcast(app, next,
                                new Intent(action).setPackage(app.getPackageName()),
                                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
                        // EVENT_WAIT: consent or detach; expiry abandons this request only.
                        main.postDelayed(expire, 120_000);
                        manager.requestPermission(device, callback);
                        return;
                    }
                    if (callback != null) {
                        callback = null;
                        app.sendBroadcast(new Intent(UsbAttachment.AUTHORIZED).setPackage(app.getPackageName()));
                    }
                    next++;
                }
                finish(true);
            } catch (RuntimeException error) { finish(false); }
        }

        @Override public void onReceive(Context context, Intent intent) {
            if (action.equals(intent.getAction())) advance();
            else if (selected.contains((UsbDevice)intent.getParcelableExtra(UsbManager.EXTRA_DEVICE))) finish(false);
        }

        private void finish(boolean granted) {
            if (done) return;
            done = true;
            main.removeCallbacks(expire);
            if (callback != null) callback.cancel();
            app.unregisterReceiver(this);
            if (!granted) Toast.makeText(app, R.string.usb_denied, Toast.LENGTH_LONG).show();
        }
    }
}
