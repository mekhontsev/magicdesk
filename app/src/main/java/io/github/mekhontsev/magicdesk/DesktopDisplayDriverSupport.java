package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.util.Log;
import android.view.Display;

import java.io.IOException;

/** Shared session operations used by display drivers. */
final class DesktopDisplayDriverSupport {
    private static final String TAG = "MagicDeskDisplayDriver";

    private DesktopDisplayDriverSupport() {
    }

    static DesktopSessionController.ShowResult showReadySecondary(final DesktopDisplayTarget target) {
        return showReadySecondary(target, DesktopSessionPolicy.USER);
    }

    static DesktopSessionController.ShowResult showReadySecondary(
            final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy) {
        if (target == null
                || target.workspaceDisplayId <= Display.DEFAULT_DISPLAY) {
            throw new IllegalArgumentException(
                    "a ready secondary display target is required");
        }
        final Context context = MagicDeskApplication.applicationContext();
        target.requireSupportedBinding();
        final DesktopDisplayTarget preparedTarget =
                DisplayProfileController.prepareTarget(
                        context, target);
        final DisplayProfileStore.Profile profile =
                DisplayProfileController.loadPreparedProfile(
                        context, preparedTarget, policy);
        if (profile != null) {
            try {
                ShellAccess.applyDisplayDensity(
                        preparedTarget.workspaceDisplayId, profile.dpi);
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "Could not prepare secondary display density",
                        error);
                CompatibilityDiagnostics.record("DISPLAY-DPI-001", "Could not prepare secondary display density",
                        "display=" + preparedTarget.workspaceDisplayId + " dpi=" + profile.dpi, error);
            }
        }
        return showPrepared(preparedTarget, policy);
    }

    static DesktopSessionController.ShowResult showPrepared(final DesktopDisplayTarget target) {
        return showPrepared(target, DesktopSessionPolicy.USER);
    }

    static DesktopSessionController.ShowResult showPrepared(
            final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy) {
        final DesktopDisplayDriver driver =
                DesktopDisplayDrivers.forTarget(target);
        try {
            final DesktopSessionController.ShowResult result =
                    DesktopSessionController.show(target, policy);
            if (result.ready && result.created
                    && driver.features().phoneTouchpad
                    && !DesktopRuntimeBridge.isLocalDesktopActiveOrStarting()
                    && MagicDeskSettings.load()
                            .openTouchpadAutomatically) {
                PhoneTouchpadController.open(target.workspaceDisplayId);
            }
            return result;
        } catch (IOException error) {
            Log.w(TAG, "Desktop launch failed", error);
            CompatibilityDiagnostics.record(
                    "DESKTOP-LAUNCH-002",
                    "Could not open MagicDesk on the selected display",
                    "kind=" + driver.kind()
                            + " display=" + target.workspaceDisplayId
                            + " error=" + error.getMessage(),
                    error);
            return DesktopSessionController.ShowResult.failed(ShellAccess.usefulMessage(error));
        }
    }

}
