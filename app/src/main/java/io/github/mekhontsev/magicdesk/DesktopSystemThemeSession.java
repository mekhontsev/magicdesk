package io.github.mekhontsev.magicdesk;

import java.io.IOException;

/** One temporary system theme shared by all active Desktop workspaces. */
final class DesktopSystemThemeSession {
    enum Preference {
        UNCHANGED, LIGHT, DARK;

        static Preference parse(final String value) {
            try { return valueOf(value); }
            catch (IllegalArgumentException | NullPointerException ignored) { return UNCHANGED; }
        }

        SystemNightMode nightMode() { return SystemNightMode.valueOf(name()); }
    }

    private final TemporarySetting<SystemNightMode> setting;

    DesktopSystemThemeSession(TemporarySetting.Access<SystemNightMode> access,
            TemporarySetting.Storage<SystemNightMode> storage) {
        setting = new TemporarySetting<>(access, storage);
    }

    boolean update(Preference preference, boolean active) throws IOException {
        if (active && preference != Preference.UNCHANGED) return setting.request(this, preference.nightMode());
        setting.release(this);
        return true;
    }

    void systemChanged() throws IOException { setting.systemChanged(); }
}
