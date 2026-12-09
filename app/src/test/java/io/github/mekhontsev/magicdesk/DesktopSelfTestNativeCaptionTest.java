package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import io.github.mekhontsev.magicdesk.platform.android.GenericAndroidPlatformDriver;

import org.junit.Test;

public final class DesktopSelfTestNativeCaptionTest {
    @Test
    public void uncoveredScenarioRecordsOnlyItsOwnDependentChecks() {
        final DesktopSelfTestResult result = new DesktopSelfTestResult(1_000L);
        final PlatformDiagnostics diagnostics =
                new GenericAndroidPlatformDriver().diagnostics();

        assertFalse(DesktopSelfTestInputSuite.prepareNativeCaptionPlacementTests(
                result, false, diagnostics));

        // The title bar placement has no frame to drag either.
        assertEquals(8, result.count(DesktopSelfTestResult.State.NOT_TESTED));
        assertEquals(0, result.count(DesktopSelfTestResult.State.PASS));
        assertEquals(0, result.count(DesktopSelfTestResult.State.WARN));
        assertEquals(0, result.count(DesktopSelfTestResult.State.FAIL));
        final String report = result.format();
        for (final String code : new String[] {
                "NATIVE-SNAP-001", "NATIVE-SNAP-002", "NATIVE-SNAP-003",
                "FOCUS-006", "FOCUS-007",
                "FRAME-SNAP-001", "FRAME-SNAP-002", "FRAME-SNAP-003"}) {
            assertTrue(report.contains("NOT_TESTED [" + code + "]"));
        }
        assertTrue(report.contains(
                "no verified native caption snap scenario for this platform"));
        assertTrue(report.contains("Desktop does not frame windows"));
        assertFalse(report.contains("FOCUS-005"));
        assertFalse(report.contains("FOCUS-008"));
        assertFalse(report.contains("MAXIMIZED-ALT-TAB"));
    }

    @Test
    public void coveredScenarioStillRequiresActualChecksToPass() {
        final DesktopSelfTestResult result = new DesktopSelfTestResult(1_000L);
        final PlatformDriver driver = PlatformDrivers.resolve(
                new PlatformDevice("nubia", "nubia", "fixture", "fixture",
                        "fixture", "fixture", 35), "", true);

        assertTrue(DesktopSelfTestInputSuite.prepareNativeCaptionPlacementTests(
                result, false, driver.diagnostics()));

        // Only the title bar placement, which windows under Android's caption lack, is skipped.
        assertEquals(3, result.count(DesktopSelfTestResult.State.NOT_TESTED));
        assertEquals(0, result.count(DesktopSelfTestResult.State.PASS));
        assertEquals(0, result.count(DesktopSelfTestResult.State.WARN));
        assertEquals(0, result.count(DesktopSelfTestResult.State.FAIL));
        final String report = result.format();
        for (final String code : new String[] {
                "FRAME-SNAP-001", "FRAME-SNAP-002", "FRAME-SNAP-003"}) {
            assertTrue(report.contains("NOT_TESTED [" + code + "]"));
        }
        for (final String code : new String[] {
                "NATIVE-SNAP-001", "NATIVE-SNAP-002", "NATIVE-SNAP-003",
                "FOCUS-006", "FOCUS-007"}) {
            assertFalse(report.contains("[" + code + "]"));
        }
    }

    @Test
    public void framedWindowsHaveNoNativeCaptionToPlaceEvenWithAVerifiedScenario() {
        final DesktopSelfTestResult result = new DesktopSelfTestResult(1_000L);
        final PlatformDriver driver = PlatformDrivers.resolve(
                new PlatformDevice("nubia", "nubia", "fixture", "fixture",
                        "fixture", "fixture", 35), "", true);

        assertFalse(DesktopSelfTestInputSuite.prepareNativeCaptionPlacementTests(
                result, true, driver.diagnostics()));

        // Their title bars place them instead, and the focus checks follow that placement.
        assertEquals(3, result.count(DesktopSelfTestResult.State.NOT_TESTED));
        assertEquals(0, result.count(DesktopSelfTestResult.State.PASS));
        assertEquals(0, result.count(DesktopSelfTestResult.State.FAIL));
        final String report = result.format();
        assertTrue(report.contains("Desktop frames its windows"));
        for (final String code : new String[] {
                "NATIVE-SNAP-001", "NATIVE-SNAP-002", "NATIVE-SNAP-003"}) {
            assertTrue(report.contains("NOT_TESTED [" + code + "]"));
        }
        for (final String code : new String[] {
                "FOCUS-006", "FOCUS-007",
                "FRAME-SNAP-001", "FRAME-SNAP-002", "FRAME-SNAP-003"}) {
            assertFalse(report.contains("[" + code + "]"));
        }
    }

    @Test
    public void aTitleBarIsGrippedBesideItsButtonsWhereverTheThemePlacesThem() {
        // Buttons at the right end of a title bar from 16 to 1476.
        assertEquals(631, DesktopSelfTestFrameSuite.gripX(16, 1476, 1246, 1468));
        // Buttons at its left end, as some themes place them.
        assertEquals(854, DesktopSelfTestFrameSuite.gripX(16, 1476, 24, 232));
    }

    @Test
    public void skippedScenarioDoesNotDisarmFailFast() {
        final DesktopSelfTestResult result = new DesktopSelfTestResult(1_000L);
        result.arm(DesktopSelfTestExecutionPolicy.FAIL_FAST);
        assertFalse(DesktopSelfTestInputSuite.prepareNativeCaptionPlacementTests(
                result, false, new GenericAndroidPlatformDriver().diagnostics()));

        final DesktopSelfTestResult.StopAfterFirstFailure failure = assertThrows(
                DesktopSelfTestResult.StopAfterFirstFailure.class,
                () -> result.add(DesktopSelfTestResult.State.FAIL,
                        "FOCUS-008", "Focus fixture", "failed"));
        assertEquals("FOCUS-008", failure.code);
        assertEquals(1, result.count(DesktopSelfTestResult.State.FAIL));
    }
}
