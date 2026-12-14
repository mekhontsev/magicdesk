package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/** Explicit show requests and their temporary permission belong to one input route. */
final class RoutedKeyboard {
    interface Request { void show() throws IOException; }

    private final TemporarySetting<SystemSettingSwitch.Value> permission;
    private boolean acquired;

    RoutedKeyboard(TemporarySetting<SystemSettingSwitch.Value> permission) {
        this.permission = permission;
    }

    void show(boolean externalWithKeyboard, BooleanSupplier current, Request request) throws IOException {
        requireCurrent(current);
        try {
            if (externalWithKeyboard && !acquired) {
                acquired = true;
                permission.request(this, SystemSettingSwitch.Value.ON);
                requireCurrent(current);
            }
            request.show();
            requireCurrent(current);
        } catch (IOException | RuntimeException error) {
            try { release(); }
            catch (IOException | RuntimeException cleanup) { ResourceCleanup.combine(error, cleanup); }
            throw error;
        }
    }

    private static void requireCurrent(BooleanSupplier current) throws IOException {
        if (!current.getAsBoolean()) throw new IOException("keyboard request was superseded");
    }

    void release() throws IOException {
        if (!acquired) return;
        acquired = false;
        permission.release(this);
    }
}
