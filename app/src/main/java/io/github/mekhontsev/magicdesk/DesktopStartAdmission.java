package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.util.Log;

/**
 * Admission for Desktop starts that do not come from the Control Panel's Start button:
 * an external display's arrival and the phone's one-tap Desktop entry. Both use the
 * Control Panel's transition afterwards.
 */
final class DesktopStartAdmission {
    private static final String TAG = "MagicDeskStartAdmission";

    private DesktopStartAdmission() {
    }

    /** Why no Desktop may start now, or null when one can. */
    static String blocked() {
        if (DesktopSelfTestRunState.isActive()) return "a self-test is running";
        if (DesktopOperations.isSessionTransitionInProgress()) return "another desktop transition is in progress";
        return null;
    }

    /**
     * The Control Panel's startup audit, without its optional notification prompt. It reads
     * device state through the privileged service, so callers run it off the UI thread.
     *
     * @return whether the runtime is authorized afterwards
     */
    static boolean authorize(final Context context) {
        if (DeviceSetupManager.isRuntimeAuthorized()) return true;
        try {
            if (!DeviceSetupManager.audit(context).canEnterMagicDesk()) return false;
        } catch (RuntimeException error) {
            Log.w(TAG, "startup audit failed", error);
            return false;
        }
        DeviceSetupManager.authorizeRuntime(context);
        return true;
    }
}
