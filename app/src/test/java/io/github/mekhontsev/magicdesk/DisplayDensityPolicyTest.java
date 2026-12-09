package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class DisplayDensityPolicyTest {
    @Test
    public void recommendedDpiKeepsAboutFullHdLogicalSpace() {
        assertEquals(108,
                DisplayDensityPolicy.recommendedExternalDpi(1280, 720, 520));
        assertEquals(160,
                DisplayDensityPolicy.recommendedExternalDpi(1920, 1080, 520));
        assertEquals(176,
                DisplayDensityPolicy.recommendedExternalDpi(1920, 1200, 520));
        assertEquals(212,
                DisplayDensityPolicy.recommendedExternalDpi(2560, 1440, 520));
        assertEquals(320,
                DisplayDensityPolicy.recommendedExternalDpi(3840, 2160, 520));
    }

    @Test
    public void builtInDesktopGetsLaptopSpaceWithoutShrinkingSmallScreensFurther() {
        // 13-inch 3392x2400 tablet: about 1520x1080 dp, close to a laptop's text size.
        assertEquals(356, DisplayDensityPolicy.recommendedBuiltInDpi(2400, 3392, 420));
        // Phones stop at Android's smallest display-size step.
        assertEquals(356, DisplayDensityPolicy.recommendedBuiltInDpi(1080, 2400, 420));
        assertEquals(272, DisplayDensityPolicy.recommendedBuiltInDpi(1600, 2560, 320));
        // Never larger than the screen's own density.
        assertEquals(240, DisplayDensityPolicy.recommendedBuiltInDpi(2160, 3840, 240));
    }

    @Test
    public void invalidResolutionFallsBackToDefaultExternalDensity() {
        assertEquals(192,
                DisplayDensityPolicy.recommendedExternalDpi(0, 0, 520));
    }
}
