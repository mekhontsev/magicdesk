package io.github.mekhontsev.magicdesk.platform.android;

import io.github.mekhontsev.magicdesk.AppLaunchTarget;
import io.github.mekhontsev.magicdesk.DesktopShellActivity;
import io.github.mekhontsev.magicdesk.DesktopUiFactory;
import io.github.mekhontsev.magicdesk.DesktopCompatibilityPolicy;
import io.github.mekhontsev.magicdesk.PlatformAudioCaptureDriver;
import io.github.mekhontsev.magicdesk.PlatformDevice;
import io.github.mekhontsev.magicdesk.PlatformDiagnostics;
import io.github.mekhontsev.magicdesk.PlatformDriver;
import io.github.mekhontsev.magicdesk.PlatformFeatures;
import io.github.mekhontsev.magicdesk.PlatformPhoneUiDriver;
import io.github.mekhontsev.magicdesk.PlatformPointerDriver;
import io.github.mekhontsev.magicdesk.PlatformProjectionDriver;
import io.github.mekhontsev.magicdesk.PlatformSelection;
import io.github.mekhontsev.magicdesk.PlatformSystemControls;
import io.github.mekhontsev.magicdesk.PlatformWindowingDriver;

import android.content.Context;
import android.os.Build;

import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** Standard Android baseline with optional vendor integrations disabled. */
public final class GenericAndroidPlatformDriver implements PlatformDriver {
    private static final PlatformSelection SELECTION = PlatformSelection.baseline("android").build();
    // MagicDesk frames windows by default; Desktop frames them only where Android's caption is
    // the legacy one whose multi-window windows have none.
    private static final PlatformFeatures FEATURES = new PlatformFeatures(
            true, true, DesktopCompatibilityPolicy.NONE
                    .with(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR, true)
                    .with(DesktopCompatibilityPolicy.Option.WINDOW_FRAMES, true), false);
    private static final PlatformWindowingDriver WINDOWING =
            new GenericAndroidWindowingDriver();
    private static final PlatformPointerDriver POINTER =
            new GenericAndroidPointerDriver();
    private static final PlatformProjectionDriver PROJECTION =
            new GenericAndroidProjectionDriver();
    private static final PlatformPhoneUiDriver PHONE_UI =
            new GenericAndroidPhoneUiDriver();
    private static final PlatformDiagnostics DIAGNOSTICS =
            new GenericAndroidPlatformDiagnostics();
    private static final PlatformAudioCaptureDriver AUDIO_CAPTURE =
            new GenericAndroidAudioCaptureDriver();

    @Override
    public String id() {
        return SELECTION.baselineId();
    }

    @Override
    public String name() {
        return "Standard Android";
    }

    @Override
    public boolean supports(final PlatformDevice device) {
        return device != null
                && device.sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM;
    }

    @Override
    public PlatformFeatures features() {
        return FEATURES;
    }

    @Override
    public PlatformSelection selection() {
        return SELECTION;
    }

    @Override
    public PlatformWindowingDriver windowing() {
        return WINDOWING;
    }

    @Override
    public PlatformPointerDriver pointer() {
        return POINTER;
    }

    @Override
    public PlatformProjectionDriver projection() {
        return PROJECTION;
    }

    @Override
    public PlatformPhoneUiDriver phoneUi() {
        return PHONE_UI;
    }

    @Override
    public PlatformDiagnostics diagnostics() {
        return DIAGNOSTICS;
    }

    @Override
    public PlatformAudioCaptureDriver audioCapture() {
        return AUDIO_CAPTURE;
    }

    @Override
    public PlatformSystemControls createSystemControls(
            final DesktopShellActivity activity,
            final DesktopUiFactory ui) {
        return PlatformSystemControls.NONE;
    }

    @Override
    public List<AppLaunchTarget> additionalLaunchTargets() {
        return Collections.emptyList();
    }

    @Override
    public void startRuntime(final Context context) {
    }

    @Override
    public void stopRuntime() {
    }

    @Override
    public void restoreRuntimeState(final Consumer<Boolean> callback) {
        if (callback != null) {
            callback.accept(Boolean.TRUE);
        }
    }
}
