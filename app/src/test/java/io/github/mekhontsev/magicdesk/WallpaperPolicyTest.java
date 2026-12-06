package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.IOException;
import org.junit.Test;

public final class WallpaperPolicyTest {
    @Test public void eachIndependentConstraintCanStopMotion() {
        assertTrue(WallpaperPolicy.animate(true, false, true, false, true, true));
        assertFalse(WallpaperPolicy.animate(false, false, true, false, true, true));
        assertFalse(WallpaperPolicy.animate(true, true, true, false, true, true));
        assertFalse(WallpaperPolicy.animate(true, false, false, false, true, true));
        assertFalse(WallpaperPolicy.animate(true, false, true, true, true, true));
        assertFalse(WallpaperPolicy.animate(true, false, true, false, false, true));
        assertFalse(WallpaperPolicy.animate(true, false, true, false, true, false));
    }

    @Test public void videoAdmissionBoundsDimensionsDurationAndRate() throws Exception {
        WallpaperPolicy.video(1920, 1080, 300_000, 60);
        WallpaperPolicy.video(1080, 1920, 1, 0);
        assertThrows(IOException.class, () -> WallpaperPolicy.video(Integer.MAX_VALUE, Integer.MAX_VALUE, 1, 30));
        assertThrows(IOException.class, () -> WallpaperPolicy.video(3840, 2160, 1, 30));
        assertThrows(IOException.class, () -> WallpaperPolicy.video(1920, 1080, 0, 30));
        assertThrows(IOException.class, () -> WallpaperPolicy.video(1920, 1080, 300_001, 30));
        assertThrows(IOException.class, () -> WallpaperPolicy.video(1920, 1080, 1, 61));
        assertThrows(IOException.class, () -> WallpaperPolicy.video(1920, 1080, 1, Float.NaN));
    }

}
