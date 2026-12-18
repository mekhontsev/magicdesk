package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.List;

/** Publishes a HOME/SECONDARY_HOME pair under the caller's HOME lease lock. */
final class HomeComponents {
    private HomeComponents() {}

    static void set(PackageManager manager, ComponentName primary, int primaryState,
            ComponentName secondary, int secondaryState) {
        int oldPrimary = manager.getComponentEnabledSetting(primary);
        if (Build.VERSION.SDK_INT >= 33) {
            if (oldPrimary == primaryState && manager.getComponentEnabledSetting(secondary) == secondaryState) return;
            manager.setComponentEnabledSettings(List.of(
                    new PackageManager.ComponentEnabledSetting(primary, primaryState, PackageManager.DONT_KILL_APP),
                    new PackageManager.ComponentEnabledSetting(secondary, secondaryState, PackageManager.DONT_KILL_APP)));
            return;
        }

        // The primary activity is the public registration marker. Publish it last, withdraw it first.
        int oldSecondary = manager.getComponentEnabledSetting(secondary);
        if (oldPrimary == primaryState) {
            if (oldSecondary != secondaryState)
                manager.setComponentEnabledSetting(secondary, secondaryState, PackageManager.DONT_KILL_APP);
        } else if (oldSecondary == secondaryState) {
            manager.setComponentEnabledSetting(primary, primaryState, PackageManager.DONT_KILL_APP);
        } else if (primaryState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            commit(manager, secondary, oldSecondary, secondaryState, primary, primaryState);
        } else {
            commit(manager, primary, oldPrimary, primaryState, secondary, secondaryState);
        }
    }

    private static void commit(PackageManager manager, ComponentName first, int previous,
            int state, ComponentName second, int secondState) {
        manager.setComponentEnabledSetting(first, state, PackageManager.DONT_KILL_APP);
        try {
            manager.setComponentEnabledSetting(second, secondState, PackageManager.DONT_KILL_APP);
        } catch (RuntimeException failure) {
            try {
                manager.setComponentEnabledSetting(first, previous, PackageManager.DONT_KILL_APP);
            } catch (RuntimeException rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        }
    }
}
