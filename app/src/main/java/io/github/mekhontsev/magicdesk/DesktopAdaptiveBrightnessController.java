package io.github.mekhontsev.magicdesk;

import android.util.Log;
import android.view.Display;

import java.io.IOException;
import java.util.concurrent.Executor;

/** Temporarily disables phone adaptive brightness while any Desktop is active. */
final class DesktopAdaptiveBrightnessController {
    private final TemporarySetting<SystemSettingSwitch.Value> mode;
    private final TemporarySetting.Preparation capture;
    private final Executor executor;
    private final LatestOperationSerializer operations = new LatestOperationSerializer();

    DesktopAdaptiveBrightnessController() {
        this(SystemSettingSwitch.brightness(), () -> ShellAccess.preserveDisplayBrightness(Display.DEFAULT_DISPLAY),
                DesktopOperations::executeSerialized);
    }

    DesktopAdaptiveBrightnessController(TemporarySetting<SystemSettingSwitch.Value> mode,
            TemporarySetting.Preparation capture, Executor executor) {
        this.mode = mode;
        this.capture = capture;
        this.executor = executor;
    }

    void reconcile(boolean enabled, java.util.List<DesktopDisplayTarget> targets) {
        boolean disable = targets.stream().anyMatch(target -> shouldDisable(enabled, target));
        var ticket = operations.supersede();
        executor.execute(() -> {
            try {
                operations.executeIfCurrent(ticket, () -> updateMode(disable));
            } catch (IOException | RuntimeException error) {
                Log.w("MagicDeskBrightness", "could not update adaptive brightness", error);
                CompatibilityDiagnostics.record("DISPLAY-BRIGHTNESS-001",
                        "Could not update adaptive brightness", "requestedDisabled=" + disable, error);
            }
        });
    }

    void release() { reconcile(false, java.util.List.of()); }

    static boolean shouldDisable(boolean enabled, DesktopDisplayTarget target) {
        return enabled && target != null;
    }

    void updateMode(boolean disable) throws IOException {
        if (disable) mode.request(this, SystemSettingSwitch.Value.OFF, capture);
        else mode.release(this);
    }
}
