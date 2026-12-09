package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class SystemControlsTest {
    private static SystemControls.Access access(SystemControls.Control control, boolean privileged,
            boolean canWrite) {
        return SystemControls.access(control, privileged, canWrite, true, true);
    }

    @Test
    public void userModeOpensSystemSettingsForRadiosAndModes() {
        for (var control : new SystemControls.Control[] {SystemControls.Control.WIFI, SystemControls.Control.BLUETOOTH,
                SystemControls.Control.MOBILE_DATA, SystemControls.Control.AIRPLANE, SystemControls.Control.DARK_MODE,
                SystemControls.Control.BATTERY_SAVER}) {
            assertEquals(control.name(), SystemControls.Access.SYSTEM_SETTINGS, access(control, false, true));
            assertEquals(control.name(), SystemControls.Access.DIRECT, access(control, true, false));
        }
    }

    @Test
    public void brightnessAndRotationAcceptTheWriteSettingsGrant() {
        for (var control : new SystemControls.Control[] {SystemControls.Control.BRIGHTNESS,
                SystemControls.Control.AUTO_ROTATE}) {
            assertEquals(SystemControls.Access.SYSTEM_SETTINGS, access(control, false, false));
            assertEquals(SystemControls.Access.DIRECT, access(control, false, true));
            assertEquals(SystemControls.Access.DIRECT, access(control, true, false));
        }
    }

    @Test
    public void missingHardwareIsUnavailableRatherThanDeferred() {
        assertEquals(SystemControls.Access.UNAVAILABLE,
                SystemControls.access(SystemControls.Control.FLASHLIGHT, true, true, false, true));
        assertEquals(SystemControls.Access.UNAVAILABLE,
                SystemControls.access(SystemControls.Control.MOBILE_DATA, true, true, true, false));
        assertEquals(SystemControls.Access.DIRECT, access(SystemControls.Control.DO_NOT_DISTURB, false, false));
        assertEquals(SystemControls.Access.DIRECT, access(SystemControls.Control.FLASHLIGHT, false, false));
    }

    @Test
    public void brightnessCurveRoundTripsAndIsMonotonic() {
        float previous = -1;
        for (int step = 0; step <= 100; step++) {
            final float position = step / 100f;
            final float linear = BrightnessCurve.toLinear(position, 0.01f, 1f);
            assertTrue("not monotonic at " + position, linear >= previous);
            previous = linear;
            assertEquals(position, BrightnessCurve.toPosition(linear, 0.01f, 1f), 0.002f);
        }
        assertEquals(0.01f, BrightnessCurve.toLinear(0, 0.01f, 1f), 1e-6f);
        assertEquals(1f, BrightnessCurve.toLinear(1, 0.01f, 1f), 1e-3f);
        assertEquals(BrightnessCurve.SETTING_MINIMUM, BrightnessCurve.toSetting(0));
        assertEquals(BrightnessCurve.SETTING_MAXIMUM, BrightnessCurve.toSetting(1));
        assertEquals(0f, BrightnessCurve.toPosition(5, 1, 1), 0);
        // Android's slider spends half its travel on the bottom twelfth of the range.
        assertEquals(1 + 254f / 12, BrightnessCurve.toLinear(0.5f, 1, 255), 0.01f);
    }
}
