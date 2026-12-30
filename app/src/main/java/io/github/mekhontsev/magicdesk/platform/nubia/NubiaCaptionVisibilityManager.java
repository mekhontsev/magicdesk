package io.github.mekhontsev.magicdesk.platform.nubia;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import io.github.mekhontsev.magicdesk.CompatibilityDiagnostics;
import io.github.mekhontsev.magicdesk.MagicDeskApplication;
import io.github.mekhontsev.magicdesk.PlatformProjectionDriver.Transport;
import io.github.mekhontsev.magicdesk.ShellAccess;

import java.io.IOException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/** Owns the recovery journal for temporary external-caption visibility overrides. */
final class NubiaCaptionVisibilityManager {
    private static final String TAG = "MagicDeskCaptions";
    private static final String PREFS = "magicdesk_caption_visibility";
    private static final String RESTORE_PREFIX = "restore_";

    private static final EnumMap<Transport, String> lastAction = new EnumMap<>(Transport.class);

    static synchronized String diagnosticSummary() {
        return "owned=" + ownedTransportsForDiagnostics() + ", last=" + lastAction;
    }

    private NubiaCaptionVisibilityManager() { }

    static synchronized boolean setTransports(Set<Transport> targets) {
        return reconcile(targets, true);
    }

    static synchronized void restoreReleased(Set<Transport> targets) {
        reconcile(targets, false);
    }

    private static boolean reconcile(Set<Transport> targets, boolean providerAvailable) {
        Context context = MagicDeskApplication.applicationContext();
        if (context == null) return false;
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean success = true;
        // A failure on one output must not skip setup or release of the other.
        for (Transport transport : Transport.values()) {
            if (transport == Transport.NONE) continue;
            String key = RESTORE_PREFIX + transport.name();
            if (targets.contains(transport)) {
                if (providerAvailable) success &= acquire(preferences, key, transport);
            } else if (preferences.contains(key)) {
                success &= restore(preferences, key, transport, providerAvailable);
            }
        }
        return success;
    }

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
        boolean original = owned && preferences.getInt(key, 1) != 0;
        if (!owned) {
            try {
                original = ShellAccess.readProjectionPrivacy(transport);
            } catch (IOException error) {
                lastAction.put(transport, "provider unavailable; filter unchanged");
                recordFailure("NUBIA-CAPTION-001", "Could not read Nubia caption privacy mode", transport, error);
                return false;
            }
            // Keep the existing integer journal readable across APK updates.
            if (!preferences.edit().putInt(key, original ? 1 : 0).commit()) {
                // A failed commit still changed the in-memory map. A retry must journal again.
                preferences.edit().remove(key).apply();
                lastAction.put(transport, "journal failed; filter unchanged");
                Log.w(TAG, "could not record caption visibility ownership");
                return false;
            }
        }
        try {
            ShellAccess.setProjectionFilter(transport, false);
            lastAction.put(transport, (owned ? "journal=" : "provider=") + original + "; requested=false");
            return true;
        } catch (IOException error) {
            recordFailure("NUBIA-CAPTION-002", "Could not enable native window captions", transport, error);
            if (!owned) restoreValue(preferences, key, transport, original);
            lastAction.put(transport, "privacy=" + original + "; override failed");
            return false;
        }
    }

    private static boolean restore(SharedPreferences preferences, String key, Transport transport,
            boolean providerAvailable) {
        boolean value = preferences.getInt(key, 1) != 0;
        if (providerAvailable) {
            try {
                value = ShellAccess.readProjectionPrivacy(transport);
            } catch (IOException unavailable) {
                Log.w(TAG, "Restoring journaled privacy for " + transport, unavailable);
                providerAvailable = false;
            }
        }
        boolean restored = restoreValue(preferences, key, transport, value);
        lastAction.put(transport, (providerAvailable ? "provider=" : "journal=") + value
                + (restored ? "; restored" : "; restore failed"));
        return restored;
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
