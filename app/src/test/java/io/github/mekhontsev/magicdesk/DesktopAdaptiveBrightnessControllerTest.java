package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import static io.github.mekhontsev.magicdesk.SystemSettingSwitch.Value.*;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class DesktopAdaptiveBrightnessControllerTest {
    @Test
    public void appliesToEveryEnabledDesktop() {
        assertFalse(DesktopAdaptiveBrightnessController.shouldDisable(
                false, DesktopDisplayTarget.wired(2)));
        assertTrue(DesktopAdaptiveBrightnessController.shouldDisable(
                true, DesktopDisplayTarget.phone()));
        assertTrue(DesktopAdaptiveBrightnessController.shouldDisable(
                true, DesktopDisplayTarget.simulated(3)));
        assertTrue(DesktopAdaptiveBrightnessController.shouldDisable(
                true, DesktopDisplayTarget.wired(2)));
        assertTrue(DesktopAdaptiveBrightnessController.shouldDisable(
                true, DesktopDisplayTarget.wireless(4)));
    }

    @Test
    public void restoresAutomaticModeChangedByMagicDesk() {
        final SettingFixture<SystemSettingSwitch.Value> mode = new SettingFixture<>(
                ON);
        final DesktopAdaptiveBrightnessController controller =
                controller(mode);

        controller.reconcile(true, List.of(DesktopDisplayTarget.wired(2)));
        controller.release();

        assertEquals(1, preserved);
        assertEquals(List.of(
                OFF,
                ON),
                mode.writes);
    }

    @Test
    public void leavesUserManualModeUnchanged() {
        final SettingFixture<SystemSettingSwitch.Value> mode = new SettingFixture<>(
                OFF);
        final DesktopAdaptiveBrightnessController controller =
                controller(mode);

        controller.reconcile(true, List.of(DesktopDisplayTarget.wired(2)));
        controller.release();

        assertTrue(mode.writes.isEmpty());
        assertEquals(0, preserved);
    }

    @Test public void overlappingWorkspacesKeepOnePolicyUntilLastClose() {
        var mode = new SettingFixture<>(ON);
        var controller = controller(mode);
        controller.reconcile(true, List.of(DesktopDisplayTarget.phone()));
        controller.reconcile(true, List.of(DesktopDisplayTarget.phone(), DesktopDisplayTarget.simulated(2)));
        controller.reconcile(true, List.of(DesktopDisplayTarget.simulated(2)));
        assertEquals(1, mode.writes.size());
        assertEquals(1, preserved);
        controller.reconcile(true, List.of());
        assertEquals(2, mode.writes.size());
    }

    @Test public void userModeChangeRelinquishesRestorationEvenAfterSwitchingBack() throws Exception {
        var mode = new SettingFixture<>(ON);
        var controller = controller(mode);
        controller.reconcile(true, List.of(DesktopDisplayTarget.phone()));
        mode.current = ON;
        setting.systemChanged();
        controller.reconcile(true, List.of(DesktopDisplayTarget.phone()));
        assertEquals(1, mode.writes.size());
        mode.current = OFF;
        setting.systemChanged();
        controller.release();
        assertEquals(1, mode.writes.size());
    }

    @Test public void failedBrightnessCaptureDoesNotChangeMode() {
        var mode = new SettingFixture<>(ON);
        preserveFails = true;
        var controller = controller(mode);
        assertThrows(IOException.class, () -> controller.updateMode(true));
        controller.release();
        assertTrue(mode.writes.isEmpty());
    }

    @Test public void failedObserverRemovalStillRestoresOwnedBrightness() {
        var mode = new SettingFixture<>(ON);
        var controller = controller(mode);
        controller.reconcile(true, List.of(DesktopDisplayTarget.phone()));
        mode.stopFails = true;
        assertThrows(IllegalStateException.class, () -> controller.updateMode(false));
        assertEquals(ON, mode.current);
    }

    @Test
    public void sessionEndSupersedesQueuedDisable() {
        final SettingFixture<SystemSettingSwitch.Value> mode = new SettingFixture<>(
                ON);
        final List<Runnable> operations = new ArrayList<>();
        final DesktopAdaptiveBrightnessController controller =
                new DesktopAdaptiveBrightnessController(
                        mode.open(), () -> preserved++, operations::add);

        controller.reconcile(true, List.of(DesktopDisplayTarget.wired(2)));
        controller.release();
        operations.forEach(Runnable::run);

        assertTrue(mode.writes.isEmpty());
        assertEquals(
                ON,
                mode.current);
    }

    @Test public void coldRecoveryRestoresOnlyAnOwnedMode() throws Exception {
        var mode = new SettingFixture<>(ON);
        controller(mode).updateMode(true);
        assertEquals(OFF, mode.current);
        mode.open().recover();
        assertEquals(ON, mode.current);
        assertEquals(1, preserved);
    }

    private int preserved;
    private boolean preserveFails;
    private TemporarySetting<SystemSettingSwitch.Value> setting;

    private DesktopAdaptiveBrightnessController controller(SettingFixture<SystemSettingSwitch.Value> mode) {
        setting = mode.open();
        return new DesktopAdaptiveBrightnessController(setting, () -> {
            if (preserveFails) throw new IOException("unavailable");
            preserved++;
        }, Runnable::run);
    }
}
