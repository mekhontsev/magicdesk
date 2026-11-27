package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;

/** User-selected Android launcher. HOME presents an existing local workspace, never starts one. */
public class LauncherHomeActivity extends FullscreenStartActivity {
    static boolean registered(Context context) {
        return context.getPackageManager().getComponentEnabledSetting(
                new ComponentName(context, LauncherHomeActivity.class))
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    static void register(Context context, boolean enabled) {
        final int state = enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        context.getPackageManager().setComponentEnabledSettings(java.util.List.of(
                new PackageManager.ComponentEnabledSetting(new ComponentName(context, LauncherHomeActivity.class),
                        state, PackageManager.DONT_KILL_APP),
                new PackageManager.ComponentEnabledSetting(new ComponentName(context, LauncherSecondaryHomeActivity.class),
                        state, PackageManager.DONT_KILL_APP)));
    }

    @Override FullscreenStartController.HostMode hostMode() {
        return FullscreenStartController.HostMode.LAUNCHER;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (accepts(getIntent())) presentLocalWorkspace();
        else finishAndRemoveTask();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!accepts(intent)) return;
        setIntent(intent);
        if (!presentLocalWorkspace()) mStart.newIntent(intent);
    }

    private boolean accepts(Intent intent) {
        if (intent == null || !Intent.ACTION_MAIN.equals(intent.getAction()) || getDisplay() == null) return false;
        final boolean secondary = intent.hasCategory(Intent.CATEGORY_SECONDARY_HOME);
        return (secondary || intent.hasCategory(Intent.CATEGORY_HOME)) &&
                DesktopHomeSurfaceRouter.acceptsHomeIntent(getDisplay().getDisplayId(), secondary);
    }

    private boolean presentLocalWorkspace() {
        final DesktopSessionSnapshot session = DesktopRuntimeBridge.getSessionSnapshot(getDisplay().getDisplayId());
        return session.hasHost() && DesktopSessionController.presentExistingSession(
                session.target(), session.policy(), null);
    }
}
