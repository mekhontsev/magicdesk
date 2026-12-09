package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.widget.Toast;

import java.io.IOException;

/**
 * Enters the phone Desktop from the launcher shortcut or the Quick Settings tile.
 *
 * <p>It reads no extras and stays in front only until the start is requested, so the
 * Desktop never starts above it. It starts the runtime while in front, as the Control
 * Panel does, and waits for the privileged service; one that is not ready in time leaves
 * the decision to the Control Panel, and incomplete setup opens Device setup, as the
 * Control Panel's Start does.
 */
public final class PhoneDesktopEntryActivity extends Activity {
    static final String ACTION_ENTER = BuildConfig.APPLICATION_ID + ".action.ENTER_PHONE_DESKTOP";
    private static final String TAG = "MagicDeskPhoneEntry";
    private static final long SHELL_READY_TIMEOUT_MILLIS = 10_000L;

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final Runnable mShellTimeout = this::openControlPanel;
    private final ShellAccess.StateListener mShellListener =
            snapshot -> mMain.post(this::onShellStateChanged);
    private boolean mWaiting;
    // Set on the UI thread; read by the admission on the task command queue.
    private volatile boolean mCancelled;
    private volatile boolean mRequested;

    @Override
    protected void onCreate(final Bundle state) {
        super.onCreate(state);
        // A recreated entry must not replay a request that was already admitted.
        if (state != null || !ACTION_ENTER.equals(getIntent().getAction())) {
            finish();
            return;
        }
        if (!PhoneDesktopMode.available()) {
            toast(this, getString(R.string.capability_android_15_required));
            finish();
            return;
        }
        if (PhoneDesktopMode.active()) {
            DesktopOperations.presentDesktopWorkspace(PhoneDesktopMode.target(), null);
            finish();
            return;
        }
        toast(this, getString(R.string.phone_desktop_entering));
        MagicDeskRuntime.startTools(this);
        mWaiting = true;
        // EVENT_WAIT: privileged service readiness reported by ShellAccess; expiry opens the
        // Control Panel, which shows the backend's state and can start it.
        mMain.postDelayed(mShellTimeout, SHELL_READY_TIMEOUT_MILLIS);
        ShellAccess.addStateListener(mShellListener);
    }

    @Override
    protected void onDestroy() {
        stopWaiting();
        // Back before the request leaves the phone as it is.
        if (!mRequested) mCancelled = true;
        super.onDestroy();
    }

    private void onShellStateChanged() {
        if (!mWaiting || !ShellAccess.isReady() || isFinishing()) return;
        stopWaiting();
        final Context context = getApplicationContext();
        TaskCommandQueue.execute(() -> admit(context));
    }

    private void stopWaiting() {
        if (!mWaiting) return;
        mWaiting = false;
        mMain.removeCallbacks(mShellTimeout);
        ShellAccess.removeStateListener(mShellListener);
    }

    /** Task command queue: the audit and the display catalog use the privileged service. */
    private void admit(final Context context) {
        final String blocked = DesktopStartAdmission.blocked();
        if (blocked != null) {
            finishWith(context, blocked);
            return;
        }
        if (!DesktopStartAdmission.authorize(context)) {
            runOnUiThread(this::openDeviceSetup);
            return;
        }
        final DesktopDisplayInfo phone;
        try {
            phone = DesktopDisplayCatalog.require(Display.DEFAULT_DISPLAY, null);
        } catch (IOException | RuntimeException error) {
            finishWith(context, ShellAccess.usefulMessage(error));
            return;
        }
        if (!phone.canHostDesktop) {
            finishWith(context, "the phone display cannot host Desktop");
            return;
        }
        if (mCancelled) return;
        mRequested = true;
        Log.i(TAG, "starting the phone Desktop");
        DesktopOperations.showDesktop(phone, result -> {
            if (result.success) return;
            CompatibilityDiagnostics.record("PHONE-DESKTOP-001",
                    "Could not enter the phone Desktop", result.message);
            toast(context, context.getString(R.string.phone_desktop_failed, result.message));
        });
        runOnUiThread(this::finish);
    }

    private void finishWith(final Context context, final String reason) {
        Log.i(TAG, "phone Desktop not started: " + reason);
        toast(context, context.getString(R.string.phone_desktop_failed, reason));
        runOnUiThread(this::finish);
    }

    private void openDeviceSetup() {
        if (isFinishing() || isDestroyed()) return;
        startActivity(DeviceSetupActivity.createLaunchIntent(this));
        finish();
    }

    private void openControlPanel() {
        if (!mWaiting || isFinishing() || isDestroyed()) return;
        stopWaiting();
        Log.i(TAG, "privileged service not ready; opening the Control Panel");
        startActivity(ControlActivity.createLaunchIntent(this));
        finish();
    }

    private static void toast(final Context context, final String text) {
        final Context application = context.getApplicationContext();
        new Handler(Looper.getMainLooper()).post(
                () -> Toast.makeText(application, text, Toast.LENGTH_SHORT).show());
    }
}
