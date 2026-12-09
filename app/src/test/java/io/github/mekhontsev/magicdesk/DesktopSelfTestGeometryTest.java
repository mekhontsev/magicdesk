package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;
import android.view.Surface;

import org.junit.Test;

public final class DesktopSelfTestGeometryTest {
    @Test public void maximizedPairChecksTheBoundsRequestedForBothTasks() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Rect {}
                static class MaximizedTaskPair {}
                static class MaximizedPresentation {
                    static MaximizedPresentation of(int display) { return new MaximizedPresentation(); }
                }
                static Rect live = new Rect();
                static List<Rect> requests = new ArrayList<>();
                static void setWindowedBounds(int display, int task, Rect bounds) {
                    requests.add(bounds);
                    live = new Rect(); // Insets changed after the first request.
                }
                static void focusTaskThroughDesktop(int d, int t) {}
                static void waitForFrontTask(int d, int t) {}
                static void waitForTaskInputFocus(int d, int t) {}
                static MaximizedTaskPair waitForMaximizedPair(int d, int first, int second, Rect expected,
                        MaximizedPresentation presentation) {
                    check(requests.equals(List.of(expected, expected)) && expected != live, "mixed snapshots");
                    return new MaximizedTaskPair();
                }
                public static void verify() throws Exception {
                    prepareMaximizedPair(4, 1, 2, live);
                }
                """ + RuntimeSourceFixture.methods("DesktopSelfTestInputSuite", "prepareMaximizedPair"));
    }
    @Test
    public void derivesWindowsFromArbitraryWorkArea() {
        final DesktopSelfTestGeometry geometry = new DesktopSelfTestGeometry(
                rect(0, 0, 1920, 1200),
                rect(0, 0, 1920, 1144),
                240);

        assertRect(geometry.primaryWindow(), 154, 114, 960, 801);
        assertRect(geometry.browserWindow(), 269, 160, 1651, 1007);
        assertRect(geometry.captionRenderSample(geometry.primaryWindow()),
                557, 124, 959, 164);
        // A frame's title bar 60 high with a 12 border, sampled across its middle rows.
        assertRect(geometry.frameTitleRenderSample(geometry.primaryWindow(), 60, 12),
                166, 124, 948, 164);
        assertRect(geometry.leftWindow(), 77, 103, 922, 961);
        assertRect(geometry.rightWindow(), 998, 103, 1843, 961);
        assertTrue(geometry.scaleFrom160Dpi(82) == 123);
    }

    @Test
    public void clicksExposedEditorOnEitherSideOfOverlappingWindows() {
        final DesktopSelfTestGeometry geometry = new DesktopSelfTestGeometry(
                rect(0, 0, 1216, 2688), rect(0, 277, 1216, 2277), 608);
        final Rect left = rect(49, 457, 885, 1957);
        final Rect right = rect(331, 457, 1167, 1957);
        assertRect(geometry.exposedEditor(left, right), 97, 657, 331, 1909);
        assertRect(geometry.exposedEditor(right, left), 885, 657, 1119, 1909);
        assertRect(geometry.exposedEditor(left, rect(0, 910, 1216, 2000)),
                97, 657, 837, 910);
        assertNull(geometry.exposedEditor(left, left));
        assertRect(geometry.exposedEditor(left, rect(950, 0, 1200, 1700)),
                97, 657, 837, 1909);
    }

    @Test
    public void minimumWidthDoesNotMoveTheNativeSnapAnchorOrIgnorePanels() {
        final DesktopSelfTestGeometry geometry = new DesktopSelfTestGeometry(
                rect(0, 0, 1216, 2688), rect(0, 277, 1216, 2277), 608)
                .withObservedWindow(rect(97, 477, 933, 1677));
        assertTrue(geometry.isNativeSideBySide(rect(0, 277, 836, 2277),
                rect(608, 277, 1444, 2277)));
        assertFalse(geometry.isSnapped(rect(0, 146, 836, 2612), true));
        assertFalse(geometry.isSnapped(rect(0, 277, 1000, 2277), true));
        assertFalse(geometry.isSnapped(rect(0, 277, 836, 2277), false));
    }

    @Test
    public void evaluatesSnapAgainstOffsetWorkArea() {
        final DesktopSelfTestGeometry geometry = new DesktopSelfTestGeometry(
                rect(0, 0, 1200, 2400),
                rect(0, 80, 1200, 2300),
                320);

        assertTrue(geometry.isSnapped(
                rect(0, 80, 600, 2300), true));
        assertTrue(geometry.isSnapped(
                rect(600, 80, 1200, 2300), false));
        assertFalse(geometry.isSnapped(
                rect(250, 200, 950, 1800), true));
        assertFalse(geometry.isSnapped(
                rect(0, 80, 600, 2400), true));
    }

    @Test
    public void evaluatesSnapAgainstTheCurrentWorkAreaAfterInsetsSettle() {
        // The navigation bar shrank after the viewport was verified, which lowers the work area.
        final DesktopSelfTestGeometry verified = new DesktopSelfTestGeometry(
                rect(0, 0, 3392, 2400), rect(0, 105, 3392, 2263), 316)
                .withObservedWindow(rect(271, 321, 1696, 1616));
        final DesktopSelfTestGeometry current = verified.withWorkArea(rect(0, 105, 3392, 2273));

        assertFalse(verified.isSnapped(rect(0, 105, 1696, 2273), true));
        assertTrue(current.isSnapped(rect(0, 105, 1696, 2273), true));
        assertTrue(current.isNativeSideBySide(
                rect(0, 105, 1696, 2273), rect(1696, 105, 3392, 2273)));
        assertRect(current.workArea, 0, 105, 3392, 2273);
        assertRect(current.displayBounds, 0, 0, 3392, 2400);
        assertEquals(verified.densityDpi, current.densityDpi);
        assertFalse(current.isSnapped(rect(0, 105, 1200, 2273), true));
    }

    @Test
    public void reusesWindowManagerMinimumSizeAcrossPlacements() {
        final DesktopSelfTestGeometry geometry = new DesktopSelfTestGeometry(
                rect(0, 0, 1216, 2688),
                rect(0, 125, 1216, 2454),
                520).withObservedWindow(rect(97, 358, 812, 1755));

        assertRect(geometry.primaryWindow(), 97, 358, 812, 1755);
        assertRect(geometry.leftWindow(), 49, 335, 764, 2081);
        assertRect(geometry.rightWindow(), 452, 335, 1167, 2081);
        assertTrue(geometry.containsWindow(rect(97, 358, 812, 1755)));
        assertFalse(geometry.containsWindow(rect(-1, 358, 812, 1755)));
    }

    @Test
    public void refreshesViewportWithoutLosingObservedMinimumSize() {
        final DesktopSelfTestGeometry geometry = new DesktopSelfTestGeometry(
                rect(0, 0, 1216, 2688),
                rect(0, 0, 1216, 2454),
                520).withObservedWindow(rect(97, 245, 812, 1718));

        final DesktopSelfTestGeometry refreshed = geometry.withViewport(
                rect(0, 0, 1216, 2688),
                rect(0, 125, 1216, 2389));

        assertRect(refreshed.workArea, 0, 125, 1216, 2389);
        final Rect window = refreshed.captionControlsWindow(false);
        assertTrue(window.right - window.left >= 715);
        assertTrue(window.bottom - window.top >= 1473);
    }

    @Test
    public void refreshesRotationUsedForNaturalInputFrames() {
        final DesktopSelfTestGeometry geometry = new DesktopSelfTestGeometry(
                rect(0, 0, 1216, 2688),
                rect(0, 125, 1216, 2454),
                520).withInputViewport(
                        rect(0, 0, 2688, 1216),
                        Surface.ROTATION_90);

        assertRect(geometry.captionControlsWindow(false),
                49, 335, 1154, 2081);
        assertRect(geometry.inputFrame(new TaskInputWindowParser.Frame(
                751, 49, 881, 1154)),
                49, 335, 1154, 465);
    }

    @Test
    public void widensPhoneWindowForNativeCaptionControls() {
        final DesktopSelfTestGeometry geometry = new DesktopSelfTestGeometry(
                rect(0, 0, 1216, 2688),
                rect(0, 125, 1216, 2454),
                520).withObservedWindow(rect(97, 358, 812, 1755));

        assertRect(geometry.captionControlsWindow(false),
                49, 335, 1154, 2081);
        assertRect(geometry.captionControlsWindow(true),
                62, 335, 1167, 2081);
    }

    @Test
    public void keepsAlreadyWideDesktopWindowUnchanged() {
        final DesktopSelfTestGeometry geometry = new DesktopSelfTestGeometry(
                rect(0, 0, 1920, 1200),
                rect(0, 0, 1920, 1144),
                160);

        assertRect(geometry.captionControlsWindow(false),
                77, 103, 922, 961);
        assertRect(geometry.captionControlsWindow(true),
                998, 103, 1843, 961);
    }

    @Test
    public void acceptsNativeSnapConstrainedByPhoneMinimumWidth() {
        final DesktopSelfTestGeometry geometry = new DesktopSelfTestGeometry(
                rect(0, 0, 1216, 2688),
                rect(0, 125, 1216, 2454),
                520).withObservedWindow(rect(97, 358, 812, 1755));

        assertTrue(geometry.isNativeSideBySide(
                rect(0, 125, 715, 2454),
                rect(608, 125, 1323, 2454)));
        assertFalse(geometry.isNativeSideBySide(
                rect(0, 125, 715, 2454),
                rect(760, 125, 1475, 2454)));
    }

    @Test
    public void mapsNaturalInputFramesIntoRotatedDisplaySpace() {
        final TaskInputWindowParser.Frame landscapeInput =
                new TaskInputWindowParser.Frame(879, 215, 1009, 1344);
        final DesktopSelfTestGeometry clockwise = new DesktopSelfTestGeometry(
                rect(0, 0, 2688, 1216),
                rect(0, 125, 2688, 943),
                520,
                Surface.ROTATION_90);
        final DesktopSelfTestGeometry upsideDown =
                new DesktopSelfTestGeometry(
                        rect(0, 0, 1216, 2688),
                        rect(0, 125, 1216, 2454),
                        520,
                        Surface.ROTATION_180);
        final DesktopSelfTestGeometry counterClockwise =
                new DesktopSelfTestGeometry(
                        rect(0, 0, 2688, 1216),
                        rect(0, 125, 2688, 943),
                        520,
                        Surface.ROTATION_270);

        assertRect(clockwise.inputFrame(landscapeInput),
                215, 207, 1344, 337);
        assertRect(upsideDown.inputFrame(
                        new TaskInputWindowParser.Frame(206, 2337, 1001, 2561)),
                215, 127, 1010, 351);
        assertRect(counterClockwise.inputFrame(
                        new TaskInputWindowParser.Frame(207, 1344, 337, 2473)),
                215, 207, 1344, 337);
    }

    @Test
    public void mapsCenteredPhysicalOutputFramesIntoDesktopSpace() {
        final DesktopSelfTestGeometry geometry =
                new DesktopSelfTestGeometry(
                        rect(0, 0, 1920, 1080),
                        rect(0, 0, 1920, 1016),
                        160)
                        .withCenteredInputOutput(rect(0, 0, 2560, 1080));

        assertRect(geometry.inputFrame(
                        new TaskInputWindowParser.Frame(
                                474, 102, 1280, 142)),
                154, 102, 960, 142);
        assertTrue(geometry.hasInputOutputOffset());
        assertEquals("output", geometry.transformedInputCoordinatesLabel());
        assertTrue(geometry.toString().contains("inputOffset=320,0"));

        final DesktopSelfTestGeometry refreshed = geometry
                .withInputViewport(rect(0, 0, 1920, 1080), Surface.ROTATION_0)
                .withViewport(
                        rect(0, 0, 1920, 1080),
                        rect(0, 0, 1920, 1016));
        assertRect(refreshed.inputFrame(
                        new TaskInputWindowParser.Frame(
                                397, 91, 1242, 131)),
                77, 91, 922, 131);
    }

    @Test
    public void sharesParsedTaskBoundsAcrossSelfTestSuites() {
        final TaskStackParser.Bounds parsed =
                new TaskStackParser.Bounds(10, 20, 300, 400);

        assertTrue(DesktopSelfTestGeometry.matches(
                parsed, rect(10, 20, 300, 400)));
        assertFalse(DesktopSelfTestGeometry.matches(
                parsed, rect(10, 20, 301, 400)));
        assertRect(DesktopSelfTestGeometry.toRect(parsed),
                10, 20, 300, 400);
        assertNull(DesktopSelfTestGeometry.toRect(null));
        assertEquals("[10,20][300,400]",
                DesktopSelfTestGeometry.format(parsed));
    }

    @Test public void remoteCoordinatesCannotMasqueradeAsASnappedWindow() {
        Rect area = rect(0, 0, 1000, 800);
        var geometry = new DesktopSelfTestGeometry(area, area, 160);
        assertTrue(geometry.isSnapped(rect(0, 0, 500, 800), true));
        assertFalse(geometry.isSnapped(rect(Integer.MIN_VALUE, 0, Integer.MIN_VALUE + 500, 800), true));
    }

    private static Rect rect(
            final int left,
            final int top,
            final int right,
            final int bottom) {
        final Rect bounds = new Rect();
        bounds.left = left;
        bounds.top = top;
        bounds.right = right;
        bounds.bottom = bottom;
        return bounds;
    }

    private static void assertRect(
            final Rect actual,
            final int left,
            final int top,
            final int right,
            final int bottom) {
        assertTrue(actual.left == left);
        assertTrue(actual.top == top);
        assertTrue(actual.right == right);
        assertTrue(actual.bottom == bottom);
    }
}
