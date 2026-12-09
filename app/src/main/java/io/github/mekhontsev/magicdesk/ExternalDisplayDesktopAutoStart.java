package io.github.mekhontsev.magicdesk;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.util.Log;
import android.view.Display;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Starts Desktop on an external display as it connects, when the user enabled
 * {@code startDesktopOnExternalDisplay}.
 *
 * <p>Only an arrival is a request. A display that was connected before the runtime
 * or the setting started, a Desktop the user closed, and a display that merely
 * changes never start one. Wired, wireless and overlay (simulated secondary)
 * outputs qualify; displays MagicDesk created for itself and other applications'
 * virtual displays do not. The start uses the Control Panel's transition and yields
 * to a self-test or a transition already in progress. A locked phone defers the start
 * until the user unlocks it, because Desktop takes HOME on the new display.
 */
final class ExternalDisplayDesktopAutoStart {
    private static final String TAG = "MagicDeskDisplayAutoStart";

    private final Context mContext;
    private final Handler mHandler;
    // Handler thread only.
    private final Set<Integer> mAwaitingUnlock = new LinkedHashSet<>();
    private BroadcastReceiver mUnlockReceiver;
    private volatile boolean mDestroyed;

    ExternalDisplayDesktopAutoStart(final Context context, final Handler handler) {
        mContext = context;
        mHandler = handler;
    }

    /** Handler thread. The catalog and settings are read on the task command queue. */
    void onDisplayAdded(final int displayId) {
        if (mDestroyed || displayId <= Display.DEFAULT_DISPLAY) return;
        TaskCommandQueue.execute(() -> evaluate(displayId));
    }

    /** Handler thread. */
    void onDisplayRemoved(final int displayId) {
        if (mAwaitingUnlock.remove(displayId) && mAwaitingUnlock.isEmpty()) unregisterUnlockReceiver();
    }

    /** Handler thread. */
    void destroy() {
        mDestroyed = true;
        mAwaitingUnlock.clear();
        unregisterUnlockReceiver();
    }

    /** Whether a connected display is an output the user attached, not one an application created. */
    static boolean qualifies(final DesktopDisplayInfo display) {
        if (display == null || display.owned || !display.canHostDesktop || display.isDefaultDisplay()) {
            return false;
        }
        return switch (display.source) {
            case "wired", "wireless", "overlay" -> true;
            default -> false;
        };
    }

    private void evaluate(final int displayId) {
        if (mDestroyed || !RuntimeCapabilities.allowsDesktop(Build.VERSION.SDK_INT)
                || !ShellAccess.isReady() || !MagicDeskSettings.load().startDesktopOnExternalDisplay) {
            return;
        }
        final DesktopDisplayInfo display;
        try {
            display = find(DesktopDisplayCatalog.read(), displayId);
        } catch (IOException | RuntimeException error) {
            report(displayId, false, "display catalog unavailable: " + ShellAccess.usefulMessage(error));
            return;
        }
        if (!qualifies(display)) return;
        final String blocked = DesktopStartAdmission.blocked();
        if (blocked != null) {
            report(displayId, false, blocked);
            return;
        }
        final KeyguardManager keyguard = mContext.getSystemService(KeyguardManager.class);
        if (keyguard != null && keyguard.isKeyguardLocked()) {
            report(displayId, true, "waiting for unlock");
            mHandler.post(() -> awaitUnlock(displayId));
            return;
        }
        if (!DesktopStartAdmission.authorize(mContext)) {
            report(displayId, false, "device setup is incomplete; open MagicDesk to finish it");
            return;
        }
        // The user may have stopped MagicDesk while the catalog and audit were read.
        if (mDestroyed) return;
        Log.i(TAG, "starting Desktop on connected display " + displayId + " (" + display.source + ")");
        DesktopOperations.showDesktop(display, result -> {
            report(displayId, result.success, result.success ? "desktop started" : result.message);
            if (!result.success) {
                CompatibilityDiagnostics.record("DISPLAY-AUTOSTART-001",
                        "Could not start Desktop on the connected display", result.message);
            }
        });
    }

    private static DesktopDisplayInfo find(final DesktopDisplayInfo[] displays, final int displayId) {
        for (final DesktopDisplayInfo display : displays) {
            if (display.id == displayId) return display;
        }
        return null;
    }

    private void awaitUnlock(final int displayId) {
        if (mDestroyed) return;
        mAwaitingUnlock.add(displayId);
        if (mUnlockReceiver == null) {
            // EVENT_WAIT: ACTION_USER_PRESENT; unbounded, ended by unlock, the display's removal
            // or the runtime's shutdown. Nothing blocks while it is pending.
            mUnlockReceiver = new BroadcastReceiver() {
                @Override public void onReceive(final Context context, final Intent intent) {
                    resumeAfterUnlock();
                }
            };
            mContext.registerReceiver(mUnlockReceiver, new IntentFilter(Intent.ACTION_USER_PRESENT), null, mHandler);
        }
        // An unlock between the queue's check and this registration sent its broadcast already.
        final KeyguardManager keyguard = mContext.getSystemService(KeyguardManager.class);
        if (keyguard == null || !keyguard.isKeyguardLocked()) resumeAfterUnlock();
    }

    private void resumeAfterUnlock() {
        final List<Integer> displays = List.copyOf(mAwaitingUnlock);
        mAwaitingUnlock.clear();
        unregisterUnlockReceiver();
        // Re-evaluated as an arrival: the setting, display and gates may have changed.
        for (final int id : displays) onDisplayAdded(id);
    }

    private void unregisterUnlockReceiver() {
        if (mUnlockReceiver == null) return;
        mContext.unregisterReceiver(mUnlockReceiver);
        mUnlockReceiver = null;
    }

    private static void report(final int displayId, final boolean success, final String detail) {
        Log.i(TAG, "display " + displayId + ": " + detail);
        try {
            DesktopAutomationEventJournal.record("display", "autoStart", success,
                    "display=" + displayId + " " + detail,
                    new org.json.JSONObject().put("displayId", displayId).put("detail", detail));
        } catch (org.json.JSONException ignored) {
            DesktopAutomationEventJournal.record("display", "autoStart", success,
                    "display=" + displayId + " " + detail);
        }
    }
}
