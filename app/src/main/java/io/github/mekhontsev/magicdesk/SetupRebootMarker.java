package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import java.io.IOException;
import java.util.function.IntSupplier;

/** Keep a pending setup change until two observations of the same boot identity source differ. */
final class SetupRebootMarker {
    private static final String KEY = "pending_boot_id";
    private static final String UNKNOWN = "unknown-current-boot";
    private static final String COUNT = "count:";

    private SetupRebootMarker() {}

    static synchronized boolean pending(Context context, String bootId) {
        var prefs = preferences(context);
        String prior = prefs.getString(KEY, "");
        if (prior.isEmpty()) return false;
        String next = observe(prior, bootId, () -> bootCount(context));
        if (!prior.equals(next)) {
            var edit = prefs.edit();
            if (next.isEmpty()) edit.remove(KEY); else edit.putString(KEY, next);
            edit.apply();
        }
        return !next.isEmpty();
    }

    static synchronized void record(Context context, String bootId) throws IOException {
        String marker = observe(UNKNOWN, bootId, () -> bootCount(context));
        if (!preferences(context).edit().putString(KEY, marker).commit())
            throw new IOException("could not save pending reboot state");
    }

    static String observe(String prior, String bootId, IntSupplier bootCount) {
        if (prior.isEmpty()) return "";
        boolean count = prior.startsWith(COUNT);
        if (!count && !bootId.isEmpty())
            return UNKNOWN.equals(prior) || prior.equals(bootId) ? bootId : "";
        if (!count && !UNKNOWN.equals(prior)) return prior;
        int n = bootCount.getAsInt();
        if (n < 0) return prior;
        String observed = COUNT + n;
        return !count || prior.equals(observed) ? observed : "";
    }

    private static int bootCount(Context context) {
        try { return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1); }
        catch (SecurityException denied) { return -1; }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("magicdesk_device_setup", Context.MODE_PRIVATE);
    }
}
