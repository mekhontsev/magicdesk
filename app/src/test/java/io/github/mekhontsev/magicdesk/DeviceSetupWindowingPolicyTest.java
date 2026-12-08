package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class DeviceSetupWindowingPolicyTest {
    @Test
    public void setupReusesBoundedCommandOwnerAndValidatedAudit() throws Exception {
        final String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/io/github/mekhontsev/magicdesk/DeviceSetupManager.java"));
        assertTrue(source.contains("BoundedProcessRunner.run("));
        assertFalse(source.contains("process.waitFor()"));
        final String configure = source.substring(source.indexOf("static Audit configure("),
                source.indexOf("static Audit restoreDefaults("));
        assertTrue(configure.contains("return after;"));
        assertFalse(configure.contains("return audit("));
        RuntimeSourceFixture.assertOrder(configure, "SetupRebootMarker.record(context, before.bootId)", "ShellAccess.run(command)");
        assertFalse(configure.contains("desktopMode"));
        assertFalse(configure.contains("SystemDesktopModeSetting.setEnabled("));
        assertFalse(configure.contains("SystemDesktopModeSetting.reset"));
        final String keep = source.substring(source.indexOf("static Audit keepWindowSettings("),
                source.indexOf("static Audit configure("));
        assertFalse(keep.contains("ShellAccess.run("));
        assertFalse(keep.contains("SetupRebootMarker.record("));
        assertFalse(keep.contains(".configure("));
        assertFalse(source.contains("requiresRebootForConfiguration"));
        assertFalse(source.contains("windowing().isReady("));
        RuntimeSourceFixture.assertOrder(configure, "if (!command.isEmpty()) {", "SetupRebootMarker.record(context, before.bootId)");
        assertTrue(configure.contains("if (before.platform.windowing().configure("));
        assertTrue(configure.indexOf("before.platform.windowing().configure(")
                < configure.lastIndexOf("SetupRebootMarker.record(context, before.bootId)"));
        final String restore = source.substring(source.indexOf("static Audit restoreDefaults("), source.indexOf("static String defaultsCommand()"));
        RuntimeSourceFixture.assertOrder(restore, "SetupRebootMarker.record(context, before.bootId)", "ShellAccess.run(defaultsCommand())",
                "before.platform.windowing().restoreDefaults()");
    }

    @Test
    public void commonWindowingRequiresOnlyFreeformAndResizing() {
        for (int enabled = 0; enabled < 4; enabled++) {
            assertEquals("enabled settings mask=" + enabled, enabled == 3,
                    DeviceSetupManager.hasRequiredWindowingSettings(
                            (enabled & 1) != 0,
                            (enabled & 2) != 0));
        }
    }

    @Test
    public void optionalPropertiesDoNotGateDesktopEntry() {
        for (final String restrictions : new String[] {"", "true", "false"}) {
            for (final String corners : new String[] {"", "true", "false"}) {
                assertTrue(audit(true, true, true, true, false,
                        restrictions, corners).canEnterMagicDesk());
            }
        }
    }

    @Test
    public void requiredPrerequisitesStillGateDesktopEntry() {
        assertFalse(audit(false, true, true, true, false, "false", "false").canEnterMagicDesk());
        assertFalse(audit(true, false, true, true, false, "false", "false").canEnterMagicDesk());
        assertFalse(audit(true, true, false, true, false, "false", "false").canEnterMagicDesk());
        assertFalse(audit(true, true, true, false, false, "false", "false").canEnterMagicDesk());
        assertFalse(audit(true, true, true, true, true, "false", "false").canEnterMagicDesk());
    }

    private static DeviceSetupManager.Audit audit(final boolean supported,
            final boolean shellReady, final boolean freeform, final boolean resizable,
            final boolean reboot, final String restrictions, final String corners) {
        return audit(supported, shellReady, freeform, resizable, reboot, restrictions, corners, false);
    }

    @Test
    public void usingCurrentSettingsAcceptsUnmodifiedFirmwareButNotMissingPrerequisites() {
        for (int mask = 0; mask < 4; mask++) {
            var audit = audit(true, true, (mask & 1) != 0, (mask & 2) != 0, false, "", "", true);
            assertEquals((mask & 1) != 0, audit.freeformEnabled);
            assertEquals((mask & 2) != 0, audit.resizableEnabled);
            assertTrue(audit.keepWindowSettings);
            assertTrue(audit.canEnterMagicDesk());
            assertEquals(DesktopSetupStatus.State.READY, DesktopSetupStatus.evaluate(
                    audit.shellReady, audit.configurationReady, audit.rebootRequired));
        }
        assertFalse(audit(false, true, false, false, false, "", "", true).canEnterMagicDesk());
        assertFalse(audit(true, false, false, false, false, "", "", true).canEnterMagicDesk());
        var pending = audit(true, true, true, false, true, "", "", true);
        assertFalse(pending.canEnterMagicDesk());
        assertEquals(DesktopSetupStatus.State.RESTART_REQUIRED, DesktopSetupStatus.evaluate(
                pending.shellReady, pending.configurationReady, pending.rebootRequired));
    }

    private static DeviceSetupManager.Audit audit(final boolean supported,
            final boolean shellReady, final boolean freeform, final boolean resizable,
            final boolean reboot, final String restrictions, final String corners,
            final boolean keep) {
        return new DeviceSetupManager.Audit("", null, shellReady, supported,
                PlatformSupportLevel.UNVERIFIED, null, null,
                "", "", "", "", "boot-id",
                freeform ? "1" : "0", resizable ? "1" : "0", restrictions, corners,
                freeform, resizable, "false".equals(restrictions), "false".equals(corners),
                keep, reboot,
                FrameworkDesktopShellApi.fromHelp(null));
    }

    @Test
    public void completeSetupDoesNotRequestAnotherWrite() {
        assertEquals("", DeviceSetupManager.globalSettingsCommand(true, true));
    }

    @Test
    public void preparationWritesOnlyMissingSettings() {
        assertEquals(
                "/system/bin/settings put global enable_freeform_support 1",
                DeviceSetupManager.globalSettingsCommand(false, true));
        assertEquals(
                "/system/bin/settings put global force_resizable_activities 1",
                DeviceSetupManager.globalSettingsCommand(true, false));
        assertEquals(
                "/system/bin/settings put global enable_freeform_support 1"
                        + " && /system/bin/settings put global force_resizable_activities 1",
                DeviceSetupManager.globalSettingsCommand(false, false));
    }

    @Test
    public void defaultsRemoveOverridesWithoutAssumedValues() {
        assertEquals(
                "/system/bin/settings delete global enable_freeform_support"
                        + " && /system/bin/settings delete global "
                        + "force_resizable_activities"
                        + " && /system/bin/settings delete global "
                        + "force_desktop_mode_on_external_displays"
                        + " && /system/bin/wm size reset -d 0"
                        + " && /system/bin/wm density reset -d 0"
                        + " && /system/bin/wm scaling auto -d 0",
                DeviceSetupManager.defaultsCommand());
    }
}
