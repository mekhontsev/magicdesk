package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.util.Log;
import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;

/** Shared Android UI automation entry point. No HOME, Desktop or accessibility-service lifecycle. */
final class AndroidUiAutomation implements AutoCloseable {
    private final AutomationAwakeLease mAwake;
    private ShellUiAutomationHandle mHandle;
    private boolean mClosed;

    AndroidUiAutomation(final Context context) { mAwake = new AutomationAwakeLease(context); }

    JSONObject execute(final String operation, final JSONObject args) throws IOException, JSONException {
        switch (operation) {
            case "send_key":
            case "input.key_chord": {
                final boolean single = operation.equals("send_key");
                final int display = single && !args.has("displayId")
                        ? DesktopRuntimeBridge.requireSingleDesktopDisplay() : AutomationJsonArguments.requiredInt(args, "displayId");
                final String key = single ? args.getString("keyCode").toUpperCase(java.util.Locale.ROOT) : null;
                DisplayOperations.sendKeys(display, AutomationInputSequence.keyCodes(
                        single ? new org.json.JSONArray().put(key) : args.getJSONArray("keys")));
                JSONObject result = new JSONObject().put("displayId", display).put("injected", true);
                if (single) result.put("keyCode", key.startsWith("KEYCODE_") ? key : "KEYCODE_" + key);
                return result;
            }
            case "device.keep_awake": return mAwake.acquire(args);
            case "device.release_awake": return mAwake.release(args.getString("leaseId"));
            case "ui.release": {
                releaseHandle();
                return new JSONObject().put("released", true);
            }
            default: return handle().execute(operation, args);
        }
    }

    JSONObject awakeState() throws JSONException { return mAwake.state(); }
    AppUpdatePowerState updatePowerState(boolean blackScreen) { return mAwake.updateState(blackScreen); }
    void restoreUpdatePower(AppUpdatePowerState state) { mAwake.restoreAfterUpdate(state); }

    private synchronized ShellUiAutomationHandle handle() throws IOException {
        if (mClosed) throw new IOException("UI automation closed");
        if (mHandle == null || !mHandle.isAlive()) mHandle = ShellAccess.openUiAutomation();
        return mHandle;
    }

    private synchronized void releaseHandle() throws IOException {
        final var handle = mHandle;
        mHandle = null;
        if (handle != null) handle.close();
    }

    @Override public void close() {
        synchronized (this) { mClosed = true; }
        ResourceCleanup.run(mAwake::close, () -> {
            try { releaseHandle(); }
            catch (IOException | RuntimeException error) { Log.w("MagicDeskUiAutomation", "UI connection cleanup failed", error); }
        });
    }
}
