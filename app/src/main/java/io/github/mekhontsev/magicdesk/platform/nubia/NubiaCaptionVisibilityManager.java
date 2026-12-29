package io.github.mekhontsev.magicdesk.platform.nubia;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import io.github.mekhontsev.magicdesk.CompatibilityDiagnostics;
import io.github.mekhontsev.magicdesk.MagicDeskApplication;
import io.github.mekhontsev.magicdesk.PlatformProjectionDriver.Transport;
import io.github.mekhontsev.magicdesk.ShellAccess;

import java.io.IOException;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/** Owns the recovery journal for temporary external-caption visibility overrides. */
final class NubiaCaptionVisibilityManager {
    private static final String TAG = "MagicDeskCaptions";
    private static final String PREFS = "magicdesk_caption_visibility";
    private static final String RESTORE_PREFIX = "restore_";

    private NubiaCaptionVisibilityManager() { }

    static synchronized boolean setTransports(Set<Transport> targets) {
        Context context = MagicDeskApplication.applicationContext();
        if (context == null) return false;
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean success = true;
        // A failure on one output must not skip setup or release of the other.
        for (Transport transport : Transport.values()) {
            if (transport == Transport.NONE) continue;
            String key = RESTORE_PREFIX + transport.name();
            if (targets.contains(transport)) {
                success &= acquire(preferences, key, transport);
            } else if (preferences.contains(key)) {
                success &= restore(preferences, key, transport);
            }
        }
        return success;
    }

    /** Exposes owned state only to the debug vendor probe so it can restore it. */
    static synchronized Set<Transport> ownedTransportsForDiagnostics() {
        Context context = MagicDeskApplication.applicationContext();
        if (context == null) return Set.of();
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<Transport> owned = EnumSet.noneOf(Transport.class);
        for (Transport transport : Transport.values()) {
            if (transport != Transport.NONE && preferences.contains(RESTORE_PREFIX + transport.name())) {
                owned.add(transport);
            }
        }
        return owned;
    }

    private static boolean acquire(SharedPreferences preferences, String key, Transport transport) {
        boolean owned = preferences.contains(key);
        boolean original = false;
        if (!owned) {
            try {
                original = ShellAccess.readProjectionPrivacy(transport);
            } catch (IOException error) {
                recordFailure("NUBIA-CAPTION-001", "Could not read Nubia caption privacy mode", transport, error);
                return false;
            }
            // Keep the existing integer journal readable across APK updates.
            if (!preferences.edit().putInt(key, original ? 1 : 0).commit()) {
                // A failed commit still changed the in-memory map. A retry must journal again.
                preferences.edit().remove(key).apply();
                Log.w(TAG, "could not record caption visibility ownership");
                return false;
            }
        }
        try {
            ShellAccess.setProjectionFilter(transport, false);
            return true;
        } catch (IOException error) {
            recordFailure("NUBIA-CAPTION-002", "Could not enable native window captions", transport, error);
            if (!owned) restoreValue(preferences, key, transport, original);
            return false;
        }
    }

    private static boolean restore(SharedPreferences preferences, String key, Transport transport) {
        boolean value;
        try {
            value = ShellAccess.readProjectionPrivacy(transport);
        } catch (IOException unavailable) {
            Log.w(TAG, "Restoring journaled privacy for " + transport, unavailable);
            value = preferences.getInt(key, 1) != 0;
        }
        return restoreValue(preferences, key, transport, value);
    }

    private static boolean restoreValue(
            SharedPreferences preferences, String key, Transport transport, boolean value) {
        try {
            ShellAccess.setProjectionFilter(transport, value);
        } catch (IOException error) {
            recordFailure("NUBIA-CAPTION-003", "Could not restore Nubia caption privacy mode", transport, error);
            return false;
        }
        if (preferences.edit().remove(key).commit()) return true;
        Log.w(TAG, "could not clear caption visibility ownership");
        return false;
    }

    private static void recordFailure(String code, String summary, Transport transport, IOException error) {
        String detail = "transport=" + transport.name().toLowerCase(Locale.ROOT) + " error=" + error.getMessage();
        CompatibilityDiagnostics.record(code, summary, detail);
        Log.w(TAG, summary + ": " + detail);
    }
}
