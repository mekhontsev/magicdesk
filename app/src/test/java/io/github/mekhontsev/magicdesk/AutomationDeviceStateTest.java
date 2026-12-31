package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import static org.junit.Assert.*;

public final class AutomationDeviceStateTest {
    @Test public void disabledDesktopIsNotARequestForPrivilegeAuthorization() throws Exception {
        final var state = new AutomationDeviceState(true, false, false, 35,
                new RuntimeLimits.Values(RuntimeLimits.Access.APP_ONLY, true, true));
        assertFalse(state.toJson(true).getBoolean("selfTestReady"));
        assertFalse(state.toJson(true).getBoolean("windowedSelfTestReady"));
        assertEquals("check_limits", state.toJson(false).getJSONArray("requiredActions").getString(0));
        assertEquals("Desktop is disabled in Limits", state.selfTestUnavailableReason());
        assertNull(state.phoneUiUnavailableReason());
    }

    @Test public void requiresAwakeUnlockedPhoneAndShell() throws Exception {
        final var ready = new AutomationDeviceState(true, false, false, 35, RuntimeLimits.DEFAULT);
        assertNull(ready.phoneUiUnavailableReason());
        assertTrue(ready.toJson(true).getBoolean("selfTestReady"));
        assertTrue(ready.toJson(true).isNull("selfTestUnavailableReason"));
        assertFalse(ready.toJson(false).getBoolean("selfTestReady"));
        assertEquals("Privileged service is not ready", ready.toJson(false).getString("selfTestUnavailableReason"));
        assertEquals("check_privileged_service", ready.toJson(false)
                .getJSONArray("requiredActions").getString(0));
        assertNotNull(new AutomationDeviceState(false, false, false, 35, RuntimeLimits.DEFAULT).phoneUiUnavailableReason());
        assertNotNull(new AutomationDeviceState(true, true, false, 35, RuntimeLimits.DEFAULT).phoneUiUnavailableReason());
        assertNotNull(new AutomationDeviceState(true, false, true, 35, RuntimeLimits.DEFAULT).phoneUiUnavailableReason());
    }

    @Test public void unknownStateNeverBecomesReady() throws Exception {
        final var missing = new AutomationDeviceState(null, null, null, 35, RuntimeLimits.DEFAULT);
        assertNotNull(missing.phoneUiUnavailableReason());
        assertFalse(missing.toJson(true).getBoolean("selfTestReady"));
        assertTrue(missing.toJson(true).isNull("interactive"));
    }

    @Test public void windowedDoesNotNeedManagedDesktopButStillNeedsAnUnlockedPhone() throws Exception {
        var limits = new RuntimeLimits.Values(RuntimeLimits.Access.SHELL, true, false);
        for (int sdk : new int[]{30, 34, 35, 36}) {
            var ready = new AutomationDeviceState(true, false, false, sdk, limits).toJson(true);
            assertTrue(ready.getBoolean("windowedSelfTestReady"));
            assertFalse(ready.getBoolean("selfTestReady"));
            assertFalse(new AutomationDeviceState(true, false, true, sdk, limits)
                    .toJson(true).getBoolean("windowedSelfTestReady"));
        }
    }

    @Test public void android14SupportsOnlyWindowedSelfTests() throws Exception {
        final var ready = new AutomationDeviceState(true, false, false, 34, RuntimeLimits.DEFAULT);
        assertNull(ready.phoneUiUnavailableReason());
        assertNotNull(ready.selfTestUnavailableReason());
        assertNull(ready.selfTestUnavailableReason(DesktopEngine.MAGICDESK));
        assertTrue(ready.toJson(true).getBoolean("windowedSelfTestReady"));
        assertFalse(ready.toJson(false).getBoolean("windowedSelfTestReady"));
        assertFalse(ready.toJson(true).getBoolean("selfTestReady"));
        assertEquals(ready.selfTestUnavailableReason(), ready.toJson(true).getString("selfTestUnavailableReason"));
        assertEquals(ready.selfTestUnavailableReason(), ready.toJson(false).getString("selfTestUnavailableReason"));
        assertEquals(0, ready.toJson(true).getJSONArray("requiredActions").length());
    }
}
