package io.github.mekhontsev.magicdesk;

import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Build;

/** User-selected Android launcher. Home navigation is scoped to the receiving display. */
public class LauncherHomeActivity extends FullscreenStartActivity {
    private int mPendingDisplay = -1;
    private final Runnable mSetupChanged = () -> runOnUiThread(this::startWhenReady);

    static boolean prefersDesktop(Context context) {
        return context.getSharedPreferences("launcher", MODE_PRIVATE).getBoolean("start_desktop", false);
    }

    static void preferDesktop(Context context, boolean enabled) {
        context.getSharedPreferences("launcher", MODE_PRIVATE).edit().putBoolean("start_desktop", enabled).apply();
    }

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
        if (!accepts(getIntent())) {
            finishAndRemoveTask();
            return;
        }
        int displayId = getDisplay().getDisplayId();
        if (DesktopRuntimeBridge.getSessionSnapshot(displayId).hasHost()) {
            // Android can create another HOME in a panel or fullscreen task area.
            MagicDeskRuntime.configureDesktopHomeDelegate(displayId, getTaskId(),
                    FrameworkActivityInputApi.requireActivityToken(this), result -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (result.success) DesktopHomeSurfaceRouter.configureDelegateWindow(getWindow());
                        presentLocalWorkspace();
                    });
        } else {
            navigateHome(getIntent(), state == null);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!accepts(intent)) return;
        setIntent(intent);
        if (!navigateHome(intent, true)) mStart.newIntent(intent);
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

    private boolean navigateHome(Intent intent, boolean fresh) {
        cancelPendingStart();
        if (presentLocalWorkspace()) return true;
        if (!fresh || intent.getBooleanExtra(DesktopHomeRoleLease.EXTRA_PRESENT_ONLY, false)
                || !prefersDesktop(this) || !RuntimeCapabilities.allowsDesktop(Build.VERSION.SDK_INT)) return false;
        final RoleManager roles = getSystemService(RoleManager.class);
        if (roles == null || !roles.isRoleHeld(RoleManager.ROLE_HOME)
                || DesktopOperations.isSessionTransitionInProgress()) return false;
        mPendingDisplay = getDisplay().getDisplayId();
        DesktopSetupStatus.addListener(mSetupChanged);
        return false; // Start stays usable until Desktop takes over.
    }

    private void startWhenReady() {
        final int id = mPendingDisplay;
        if (id < 0) return;
        final DesktopSetupStatus.State state = DesktopSetupStatus.current().state();
        if (state == DesktopSetupStatus.State.CHECKING) return;
        cancelPendingStart();
        if (state == DesktopSetupStatus.State.READY && ShellAccess.isReady()
                && getDisplay() != null && getDisplay().getDisplayId() == id && !isFinishing() && !isDestroyed()) {
            DesktopOperations.startLocalDesktop(id);
        }
    }

    private void cancelPendingStart() {
        if (mPendingDisplay < 0) return;
        mPendingDisplay = -1;
        DesktopSetupStatus.removeListener(mSetupChanged);
    }

    @Override protected void onStop() {
        ResourceCleanup.run(this::cancelPendingStart, super::onStop);
    }
}
