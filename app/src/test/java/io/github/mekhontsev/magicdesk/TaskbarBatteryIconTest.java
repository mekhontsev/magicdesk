package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class TaskbarBatteryIconTest {
    @Test public void inlineArtworkIsCenteredOnTheTextLine() {
        // Text spans baseline-30 to baseline+8; its center is baseline-11.
        final int top = UiBatteryDrawable.centeredTop(100, -30, 8, 16);
        assertEquals(89, top + 16 / 2);
        assertEquals(0, UiBatteryDrawable.extraLineHeight(-30, 8, 16));
        // Artwork taller than the text grows the line by the difference.
        assertEquals(12, UiBatteryDrawable.extraLineHeight(-10, 2, 24));
        assertEquals(UiBatteryDrawable.centeredTop(50, -10, 2, 24) + 12, 50 + (-10 + 2) / 2);
    }

    @Test public void trayBatteryArtworkIsCenteredWithItsItem() throws Exception {
        // A start compound drawable stays at the start edge of a fixed-width item, away from
        // the centered hover highlight; inline artwork is centered with the percentage.
        final String update = RuntimeSourceFixture.methods("TaskbarController", "updateBattery");
        assertTrue(update.contains("mBatteryIcon.inline(iconWidth, iconHeight,"));
        assertTrue(update.contains("setCompoundDrawablesRelative(null, aboveText ? mBatteryIcon : null, null, null)"));
        assertFalse(update.contains("setCompoundDrawablesRelative(batteryStyle"));
        final String create = java.nio.file.Files.readString(RuntimeSourceFixture.sourcePath("TaskbarController"));
        assertTrue(create.contains("mBatteryStatus.setGravity(Gravity.CENTER)"));
    }
}
