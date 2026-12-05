package io.github.mekhontsev.magicdesk;

import android.content.Context;
import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;

/** Semantic UI dispatch is independent of MCP, Desktop and the graphical display protocol. */
final class UiAutomation implements AutoCloseable {
    private final AndroidUiAutomation android;
    private final LinuxUiAutomation linux = new LinuxUiAutomation();
    UiAutomation(Context context) { android = new AndroidUiAutomation(context); }
    JSONObject execute(String operation, JSONObject args) throws IOException, JSONException {
        boolean linuxTarget = operation.startsWith("ui.")
                && (args.has("sessionId") || LinuxUiAutomation.handles(args.optString("elementId", "")));
        return linuxTarget ? linux.execute(operation, args) : android.execute(operation, args);
    }
    JSONObject awakeState() throws JSONException { return android.awakeState(); }
    AppUpdatePowerState updatePowerState(boolean blackScreen) { return android.updatePowerState(blackScreen); }
    void restoreUpdatePower(AppUpdatePowerState state) { android.restoreUpdatePower(state); }
    @Override public void close() { ResourceCleanup.run(linux::close, android::close); }
}
