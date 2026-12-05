package io.github.mekhontsev.magicdesk;

import android.util.Log;
import android.view.Display;

/** Opens and maintains MagicDesk's phone-side touchpad. */
final class PhoneTouchpadController {
    private static final String TAG = "MagicDeskTouchpad";

    private PhoneTouchpadController() {
    }

    static boolean canOpen() {
        final int displayId = MagicDeskRuntime.inputDisplayId();
        return displayId > Display.DEFAULT_DISPLAY && ShellAccess.isReady()
                && MagicDeskRuntime.isPointerTransportReady(displayId);
    }

    static void open() {
        final int displayId = MagicDeskRuntime.inputDisplayId();
        if (displayId > Display.DEFAULT_DISPLAY) {
            open(displayId);
            return;
        }
        Log.w(TAG, "cannot open touchpad: no external input target");
    }

    static void open(final int displayId) {
        if (!isSupported(displayId)) {
            return;
        }
        MagicDeskTouchpadActivity.open(
                MagicDeskApplication.applicationContext(), displayId);
    }

    static boolean isVisible() {
        final int displayId = MagicDeskRuntime.inputDisplayId();
        return isSupported(displayId)
                && MagicDeskTouchpadActivity.isVisible(displayId);
    }

    static boolean shouldRemainVisible(final int displayId) {
        return isSupported(displayId)
                && MagicDeskTouchpadActivity.isRequested(displayId);
    }

    static void restoreIfMissing(int displayId) {
        if (!MagicDeskTouchpadActivity.isVisible(displayId)) restoreRequestedTask(displayId);
    }

    static boolean restoreRequestedTask(final int displayId) {
        if (!isSupported(displayId)
                || !MagicDeskTouchpadActivity.isRequested(displayId)) {
            return false;
        }
        if (MagicDeskTouchpadActivity.bringRequestedTaskToFront(
                MagicDeskApplication.applicationContext(), displayId)) {
            return true;
        }
        return MagicDeskTouchpadActivity.startIfRequested(
                MagicDeskApplication.applicationContext(), displayId);
    }

    static boolean bringRequestedTaskToFront(final int displayId) {
        return isSupported(displayId)
                && MagicDeskTouchpadActivity.bringRequestedTaskToFront(
                        MagicDeskApplication.applicationContext(),
                        displayId);
    }

    static void release(final int displayId) {
        MagicDeskTouchpadActivity.release(displayId);
    }

    static boolean isSupported(final int displayId) {
        if (displayId <= Display.DEFAULT_DISPLAY) {
            return false;
        }
        return MagicDeskRuntime.inputDisplayId() == displayId;
    }

}
