package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import static org.junit.Assert.*;

public final class WallpaperFrameClockTest {
    @Test public void vsyncPacingCapsFramesWithoutCatchUpWorkOrWallClockTime() {
        var clock = new WallpaperFrameClock(30);
        assertTrue(clock.frame(10_000_000_000L)); assertEquals(0, clock.seconds(), 0);
        assertFalse(clock.frame(10_016_666_667L));
        assertTrue(clock.frame(10_033_333_334L));
        assertFalse(clock.frame(10_033_333_334L));
        assertTrue(clock.frame(30_000_000_000L)); assertEquals(20, clock.seconds(), .0001);
        assertFalse(clock.frame(30_000_000_001L));
        assertThrows(IllegalArgumentException.class, () -> new WallpaperFrameClock(0));
        assertThrows(IllegalArgumentException.class, () -> new WallpaperFrameClock(61));
    }

    @Test public void requestedRateIsNotRoundedDownToADisplayDivisor() {
        for (int hz : new int[]{60, 90, 120}) {
            for (int fps : new int[]{24, 25, 30, 50, 60}) {
                var clock = new WallpaperFrameClock(fps);
                int frames = 0;
                for (int i = 0; i < 2 * hz; i++) {
                    if (clock.frame(i * 1_000_000_000L / hz)) frames++;
                }
                assertEquals(fps + " FPS on " + hz + " Hz", 2 * fps, frames);
            }
        }
    }
}
