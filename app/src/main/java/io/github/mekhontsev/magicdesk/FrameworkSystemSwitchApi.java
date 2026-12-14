package io.github.mekhontsev.magicdesk;

import android.os.Bundle;
import android.provider.Settings;

import java.io.IOException;

/** SettingsProvider calls for the two session switches, under shell identity. */
final class FrameworkSystemSwitchApi {
    private FrameworkSystemSwitchApi() {}

    static SystemSettingSwitch.Value read(int userId, SystemSettingSwitch.Key key)
            throws ReflectiveOperationException, IOException {
        Bundle result = call(userId, key, "GET", new Bundle());
        if (result == null || !result.containsKey("value")) {
            throw new IOException("Missing Android settings response for " + key);
        }
        return SystemSettingSwitch.Value.parse(result.getString("value"));
    }

    static void write(int userId, SystemSettingSwitch.Key key, SystemSettingSwitch.Value value)
            throws ReflectiveOperationException {
        Bundle args = new Bundle();
        boolean delete = value == SystemSettingSwitch.Value.ABSENT;
        if (!delete) args.putString("value", value == SystemSettingSwitch.Value.ON ? "1" : "0");
        call(userId, key, delete ? "DELETE" : "PUT", args);
    }

    private static Bundle call(int userId, SystemSettingSwitch.Key key, String operation, Bundle args)
            throws ReflectiveOperationException {
        args.putInt("_user", userId);
        return FrameworkPrivilegedProcessApi.callProvider(userId, Settings.AUTHORITY,
                operation + (key.secure ? "_secure" : "_system"), key.name, args);
    }
}
