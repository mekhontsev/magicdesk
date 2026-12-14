package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;

/** App-private, per-profile recovery for a single Android policy. */
final class SettingJournal<T extends Enum<T>> implements TemporarySetting.Storage<T> {
    private final SharedPreferences preferences;
    private final Class<T> type;

    SettingJournal(Context context, String name, Class<T> type) {
        preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE);
        this.type = type;
    }

    @Override public SettingChange<T> read() throws IOException {
        if (!preferences.contains("previous")) return null;
        try {
            return new SettingChange<>(value("previous"), value("applied"),
                    preferences.contains("unconfirmedFrom") ? value("unconfirmedFrom") : null);
        } catch (IllegalArgumentException | ClassCastException error) {
            throw new IOException("Invalid temporary setting record", error);
        }
    }

    private T value(String key) { return Enum.valueOf(type, preferences.getString(key, "")); }

    @Override @SuppressLint("ApplySharedPref")
    public void write(SettingChange<T> change) throws IOException {
        SharedPreferences.Editor editor = preferences.edit().clear();
        if (change != null) {
            editor.putString("previous", change.previous().name()).putString("applied", change.applied().name());
            if (change.unconfirmedFrom() != null) editor.putString("unconfirmedFrom", change.unconfirmedFrom().name());
        }
        if (!editor.commit()) throw new IOException("Could not persist temporary setting record");
    }
}
