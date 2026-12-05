package io.github.mekhontsev.magicdesk.platform.nubia;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public final class NubiaHdmiModeControllerTest {
    private static final String TV_MODES =
            "1920x1080 240 0\n"
                    + "4096x2160 24 4\n"
                    + "3840x2160 60 2\n"
                    + "3840x2160 50 2\n"
                    + "2560x1440 120 0\n"
                    + "1920x1080 120 2\n";

    @Test
    public void nativeChoosesPanelResolutionBeforeRefreshRate() {
        final NubiaHdmiModeController.Selection selection =
                select(null, TV_MODES);

        assertMode(selection.current, 1920, 1080, 240, 0);
        assertMode(selection.target, 3840, 2160, 60, 2);
        assertTrue(selection.configurable);
    }

    @Test
    public void systemFallbackReportsCurrentModeWithoutOfferingChanges() {
        final NubiaHdmiModeController.Mode mode =
                new NubiaHdmiModeController.Mode(1920, 1080, 75, 0);
        final NubiaHdmiModeController.Selection selection =
                NubiaHdmiModeController.systemSelection(
                        mode, "Permission denied");

        assertFalse(selection.configurable);
        assertEquals("Permission denied", selection.detail);
        assertEquals(1, selection.availableModes.size());
        assertSame(mode, selection.current);
        assertSame(mode, selection.target);
        assertSame(selection, selection.withPreferredTiming("3840x2160@60"));
    }

    @Test
    public void publicModesUseSavedTimingAndExposeSystemDefault() {
        final NubiaHdmiModeController.Mode current =
                new NubiaHdmiModeController.Mode(1920, 1080, 60, 0);
        final NubiaHdmiModeController.Mode faster =
                new NubiaHdmiModeController.Mode(1920, 1080, 120, 0);

        final NubiaHdmiModeController.Selection selected =
                NubiaHdmiModeController.systemModeSelection(
                        current,
                        Arrays.asList(current, faster),
                        faster.timingKey());
        final NubiaHdmiModeController.Selection invalid =
                NubiaHdmiModeController.systemModeSelection(
                        current,
                        Arrays.asList(current, faster),
                        "3840x2160@60");

        assertTrue(selected.configurable);
        assertSame(faster, selected.target);
        assertSame(current, invalid.target);
        assertFalse(selected.isSystemDefaultRequested());
        assertTrue(invalid.isSystemDefaultRequested());

        final NubiaHdmiModeController.Selection system =
                NubiaHdmiModeController.systemModeSelection(
                        current,
                        Arrays.asList(current, faster),
                        null);
        assertTrue(system.supportsSystemDefault());
        assertTrue(system.isSystemDefaultRequested());
    }

    @Test
    public void socFallbackChoosesNativeUltrawideMode() {
        final NubiaHdmiModeController.Mode fullHd =
                new NubiaHdmiModeController.Mode(1920, 1080, 75, 0);
        final NubiaHdmiModeController.Mode ultrawide =
                new NubiaHdmiModeController.Mode(2560, 1080, 75, 0);

        final NubiaHdmiModeController.Selection selection =
                NubiaHdmiModeController.socSelection(
                        "test-soc",
                        "Test SoC",
                        fullHd,
                        Arrays.asList(fullHd, ultrawide),
                        null);

        assertMode(selection.current, 1920, 1080, 75, 0);
        assertMode(selection.target, 2560, 1080, 75, 0);
        assertTrue(selection.configurable);
        assertFalse(selection.supportsSystemDefault());
        assertEquals("test-soc", selection.socBackendId);
    }

    @Test public void supportedTimingDoesNotStandInForAnUnknownActiveConfig() {
        var desired = new NubiaHdmiModeController.Mode(2560, 1440, 60, 0);
        var missing = new NubiaHdmiModeController.Mode(1920, 1080, 60, 0);
        for (var active : Arrays.asList(null, missing)) {
            var selection = NubiaHdmiModeController.socSelection(
                    "test", "SoC", active, List.of(desired), desired.timingKey());
            assertNull(selection.current);
            assertSame(desired, selection.target);
            assertFalse(selection.target.sameTiming(selection.current));
        }
    }

    @Test
    public void socFallbackIsUsedOnlyWhenItAddsATiming() {
        final NubiaHdmiModeController.Mode fullHd =
                new NubiaHdmiModeController.Mode(1920, 1080, 75, 0);
        final NubiaHdmiModeController.Mode ultrawide =
                new NubiaHdmiModeController.Mode(2560, 1080, 75, 0);
        final NubiaHdmiModeController.Selection publicSelection =
                NubiaHdmiModeController.systemModeSelection(
                        fullHd,
                        Arrays.asList(fullHd),
                        null);
        final NubiaHdmiModeController.Selection same =
                NubiaHdmiModeController.socSelection(
                        "test-soc",
                        "Test SoC",
                        fullHd,
                        Arrays.asList(fullHd),
                        null);
        final NubiaHdmiModeController.Selection expanded =
                NubiaHdmiModeController.socSelection(
                        "test-soc",
                        "Test SoC",
                        fullHd,
                        Arrays.asList(fullHd, ultrawide),
                        null);

        assertFalse(NubiaHdmiModeController.addsTiming(
                same, publicSelection));
        assertTrue(NubiaHdmiModeController.addsTiming(
                expanded, publicSelection));
    }

    @Test
    public void explicitTimingSelectsAnyAdvertisedMode() {
        final NubiaHdmiModeController.Selection nativeSelection =
                select(null, TV_MODES);
        final NubiaHdmiModeController.Selection fullHdSelection =
                select("1920x1080@240", TV_MODES);
        final NubiaHdmiModeController.Selection cinemaSelection =
                select("4096x2160@24", TV_MODES);

        assertMode(nativeSelection.target, 3840, 2160, 60, 2);
        assertMode(fullHdSelection.target, 1920, 1080, 240, 0);
        assertMode(cinemaSelection.target, 4096, 2160, 24, 4);
    }

    @Test
    public void vendorListKeepsAllAdvertisedResolutions() {
        final NubiaHdmiModeController.Selection selection = select(
                null,
                "1920x1200 120 0\n"
                        + "1920x1200 60 0\n"
                        + "1920x1080 120 2\n"
                        + "1600x1200 60 0\n"
                        + "1280x720 60 2\n"
                        + "640x480 60 1\n");

        assertEquals(6, selection.availableModes.size());
        assertMode(selection.availableModes.get(0), 1920, 1200, 120, 0);
        assertMode(selection.availableModes.get(1), 1920, 1200, 60, 0);
        assertMode(selection.availableModes.get(2), 1600, 1200, 60, 0);
        assertMode(selection.availableModes.get(3), 1920, 1080, 120, 2);
        assertMode(selection.availableModes.get(4), 1280, 720, 60, 2);
        assertMode(selection.availableModes.get(5), 640, 480, 60, 1);
    }

    @Test
    public void lowerAdvertisedResolutionRemainsSelectableWithoutChangingDefault() {
        final NubiaHdmiModeController.Selection selection = select(
                null,
                "1280x720 60 2\n"
                        + "1920x1080 120 2\n"
                        + "1280x720 60 2\n"
                        + "640x480 60 1\n");

        assertEquals(3, selection.availableModes.size());
        assertMode(selection.availableModes.get(0), 1920, 1080, 120, 2);
        assertMode(selection.target, 1920, 1080, 120, 2);
        assertMode(selection.withPreferredTiming("1280x720@60").target,
                1280, 720, 60, 2);
        assertMode(selection.withPreferredTiming("640x480@60").target,
                640, 480, 60, 1);
    }

    @Test
    public void explicitResolutionChoosesItsHighestRefreshRate() {
        final NubiaHdmiModeController.Selection selection = select(
                "2560x1440@120", TV_MODES);

        assertMode(selection.target, 2560, 1440, 120, 0);
    }

    @Test
    public void nativeModeRetainsNonstandardAspectRatio() {
        final NubiaHdmiModeController.Selection selection = select(
                null,
                "1920x1080 120 2\n"
                        + "1920x1200 120 0\n"
                        + "1920x1200 60 0\n");

        assertMode(selection.current, 1920, 1080, 120, 2);
        assertMode(selection.target, 1920, 1200, 120, 0);
    }

    @Test
    public void savedFullHdTimingOverridesLargerNativeMode() {
        final NubiaHdmiModeController.Selection selection = select(
                "1920x1080@120",
                "1920x1200 120 0\n"
                        + "1920x1080 60 0\n"
                        + "1920x1080 120 2\n");

        assertMode(selection.target, 1920, 1080, 120, 2);
    }

    @Test
    public void vendorListPreservesExplicitWideTimingAndRefreshRate() {
        final NubiaHdmiModeController.Selection selection = select(
                "2560x1080@144",
                "1920x1080 120 2\n"
                        + "2560x1080 144 0\n"
                        + "2560x1080 75 0\n"
                        + "3440x1440 165 0\n");

        assertEquals(4, selection.availableModes.size());
        assertMode(selection.target, 2560, 1080, 144, 0);
        assertMode(selection.withPreferredTiming(null).target,
                3440, 1440, 165, 0);
    }

    @Test
    public void systemDefaultDoesNotApplyOrClearPhysicalMode() throws Exception {
        final NubiaHdmiModeController.Mode current =
                new NubiaHdmiModeController.Mode(1920, 1080, 120, 0);
        final NubiaHdmiModeController.Selection selection =
                NubiaHdmiModeController.systemModeSelection(
                        current, Arrays.asList(current), null);

        // No context or shell is needed when the system owns the timing.
        assertEquals(7, NubiaHdmiModeController.applyIfNeeded(null, 7, "port-7", selection));
    }

    @Test
    public void matchingTimingAndReadOnlyOutputNeedNoReconfiguration() throws Exception {
        final NubiaHdmiModeController.Selection matching = select(
                "1920x1080@120", TV_MODES.replace("240 0", "120 2"));
        final NubiaHdmiModeController.Selection readOnly =
                NubiaHdmiModeController.systemSelection(
                        matching.current, "read only");

        assertEquals(7, NubiaHdmiModeController.applyIfNeeded(null, 7, "port-7", matching));
        assertEquals(7, NubiaHdmiModeController.applyIfNeeded(null, 7, "port-7", readOnly));
        assertEquals(7, NubiaHdmiModeController.applyIfNeeded(null, 7, "port-7", null));
    }

    @Test
    public void unavailableSavedTimingFallsBackToNative() {
        final NubiaHdmiModeController.Selection selection = select(
                "3840x2160@60",
                "1920x1080 120 0\n640x480 60 1\n");

        assertNotNull(selection);
        assertMode(selection.target, 1920, 1080, 120, 0);
    }

    @Test
    public void malformedVendorLinesAreIgnored() {
        final List<NubiaHdmiModeController.Mode> modes =
                NubiaHdmiModeController.parseModes(
                        "garbage\n1920x1080 60 2\n0x1080 60 2\n");

        assertEquals(1, modes.size());
        assertMode(modes.get(0), 1920, 1080, 60, 2);
    }

    @Test
    public void duplicateTimingsUseTheVendorPreferredAspect() {
        final NubiaHdmiModeController.Selection selection = select(
                "1280x720@60",
                "1280x720 60 0\n"
                        + "1280x720 60 2\n");

        assertEquals(1, selection.availableModes.size());
        assertMode(selection.target, 1280, 720, 60, 2);
    }

    private static NubiaHdmiModeController.Selection select(
            final String preferredTiming,
            final String modes) {
        return NubiaHdmiModeController.select(
                preferredTiming,
                NubiaHdmiModeController.parseModes(modes));
    }

    private static void assertMode(
            final NubiaHdmiModeController.Mode mode,
            final int width,
            final int height,
            final int refreshRate,
            final int pictureAspect) {
        assertNotNull(mode);
        assertEquals(width, mode.width);
        assertEquals(height, mode.height);
        assertEquals(refreshRate, mode.refreshRate);
        assertEquals(pictureAspect, mode.pictureAspect);
    }
}
