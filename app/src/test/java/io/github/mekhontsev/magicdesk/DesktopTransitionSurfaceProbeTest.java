package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class DesktopTransitionSurfaceProbeTest {
    @Test public void initialCompositionMustSettleBeforeTransitionSampling() {
        var baseline = new DesktopTransitionSurfaceProbe.Baseline(0xff677781);
        assertFalse(baseline.sample(0xff495a64));
        assertFalse(baseline.sample(0xff455760));
        assertFalse(baseline.sample(0xff40535c)); // Drift from the anchor, not just the previous frame.
        assertFalse(baseline.sample(0xff09121b));
        assertFalse(baseline.sample(0xff09121b));
        assertTrue(baseline.sample(0xff09121b));
        assertFalse(DesktopTransitionSurfaceProbe.sameColor(0xff677781, 0xff09121b));
    }

    @Test
    public void preservesLogicalCaptureSourceInTransferReference() {
        final DesktopTransitionSurfaceProbe.Reference reference =
                DesktopTransitionSurfaceProbe.Reference.parse(
                        new String[]{"observation", "l:7", "1800", "500", "ff102030"}, 1);

        assertEquals(7, reference.captureSource.logicalDisplayId);
        assertFalse(reference.captureSource.isPhysical());
        assertEquals(1800, reference.x);
        assertEquals(500, reference.y);
        assertEquals(0xFF102030, reference.color);
    }

    @Test
    public void preservesPhysicalCaptureSourceInCommandArguments() {
        final DisplayCaptureSource source = DisplayCaptureSource.parse(
                "p:25,21");
        final DesktopTransitionSurfaceProbe.Reference reference =
                new DesktopTransitionSurfaceProbe.Reference(
                        source, 1800, 500, 0xFF102030);

        assertTrue(source.isPhysical());
        assertEquals(25, source.logicalDisplayId);
        assertEquals("21", source.physicalDisplayId);
        assertEquals("p:25,21 1800 500 ff102030",
                reference.commandArguments());
    }

    @Test
    public void fullscreenRequiresAllSamplesInOneComposedFrame() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                record Rect(int left, int top, int right, int bottom) {
                    int width() { return right - left; }
                    int height() { return bottom - top; }
                    int centerX() { return left + width()/2; }
                    int centerY() { return top + height()/2; }
                    boolean isEmpty() { return width() <= 0 || height() <= 0; }
                }
                static class DisplayCaptureSource {}
                static final int BLUE = 0xff305080, WHITE = -1, BLACK = 0xff000000;
                static int captures, checks, retry, now;
                static final int STEP_TIMEOUT_MILLIS = 2, POLL_MILLIS = 1;
                static class SystemClock { static int uptimeMillis() { return now; } }
                static class BoundedStateAwaiter {
                    enum Reason { TASK_VISIBILITY }
                    static void pause(Reason reason, long ms) { now += ms; }
                }
                static class DesktopSelfTestRunState { static void checkpoint() { checks++; } }
                static class DesktopSelfTestGeometry { static String format(Rect r) { return r.toString(); } }
                static class DesktopTransitionSurfaceProbe {
                    static boolean sameColor(int a, int b) { return a == b; }
                    static String formatColor(int c) { return Integer.toHexString(c); }
                }
                static class ShellAccess {
                    static int[] captureDisplayPixels(DisplayCaptureSource src, int[] x, int[] y) {
                        check(src == source, "wrong output");
                        captures++;
                        if (x.length == 5) {
                            check(Arrays.equals(x, new int[]{25,25,87,50,50})
                                    && Arrays.equals(y, new int[]{62,100,100,16,33}), "wrong letterbox points");
                            return new int[]{BLUE, BLUE, WHITE, BLACK, BLACK};
                        }
                        check(Arrays.equals(x, new int[]{50,50,175,50})
                                && Arrays.equals(y, new int[]{12,50,50,12}), "wrong fullscreen points");
                        if (retry > 0) return --retry % 2 == 0 ? new int[]{BLUE, BLUE, BLACK, BLUE}
                                : new int[]{BLACK, BLUE, WHITE, BLACK};
                        return new int[]{BLUE, BLUE, WHITE, BLUE};
                    }
                }
                static final DisplayCaptureSource source = new DisplayCaptureSource();
                public static void verify() throws Exception {
                    Rect wide = new Rect(0,0,200,100);
                    retry = 2;
                    try { verifyFullscreenFixtureSurface(source, wide, wide); throw new AssertionError("mixed frames passed"); }
                    catch (IOException rejected) { check(captures == 2 && checks == 2, "wrong sampling count"); }
                    verifyFullscreenFixtureSurface(source, wide, wide);
                    verifyFullscreenFixtureSurface(source, new Rect(0,0,100,200), new Rect(0,50,100,150));
                    try { verifyFullscreenFixtureSurface(source, wide, new Rect(-20,0,220,100));
                        throw new AssertionError("overflowing content admitted"); }
                    catch (IOException rejected) { check(captures == 4, "invalid area was sampled"); }
                }
                """ + RuntimeSourceFixture.methods("DesktopSelfTestWindowSuite", "verifyFullscreenFixtureSurface",
                "isTransitionFixtureColor", "isSurfaceMarkerColor"));
    }

    @Test
    public void parsesTransitionObservation() throws Exception {
        final String output = "transition-surface-changed=true\n"
                + "transition-pixels=start:ff102030,before:ff102030,"
                + "settled:ff777777\n";

        assertTrue(DesktopTransitionSurfaceProbe
                .parseReportedSurfaceChange(output));
        assertEquals(
                "start:ff102030,before:ff102030,settled:ff777777",
                DesktopTransitionSurfaceProbe.parseReportedSamples(output));
        assertFalse(DesktopTransitionSurfaceProbe
                .parseReportedSurfaceChange(
                        "transition-surface-changed=false\n"));
    }

    @Test
    public void parsesOptionalProbeError() {
        assertEquals(
                "capture unavailable",
                DesktopTransitionSurfaceProbe.parseReportedError(
                        "transition-probe-error=capture unavailable\n"));
        assertEquals(
                "",
                DesktopTransitionSurfaceProbe.parseReportedError(
                        "transition-surface-changed=false\n"));
    }

    @Test
    public void comparesPixelColorsWithSmallCaptureTolerance() {
        assertTrue(DesktopTransitionSurfaceProbe.sameColor(
                0xFF102030, 0xFF14242C));
        assertTrue(DesktopTransitionSurfaceProbe.sameColor(
                0xFFE8CDDD, 0xFFE6C8DA));
        assertFalse(DesktopTransitionSurfaceProbe.sameColor(
                0xFF102030, 0xFF303030));
    }

    @Test
    public void acceptsBoundedSystemDimWithoutAcceptingReplacementSurface() {
        assertTrue(DesktopTransitionSurfaceProbe.sameColor(
                0xFF8A98A4, 0xFF7F8F9B));
        assertFalse(DesktopTransitionSurfaceProbe.sameColor(
                0xFF8A98A4, 0xFF7F7F7F));
        assertFalse(DesktopTransitionSurfaceProbe.sameColor(
                0xFF8A98A4, 0xFF303030));
    }

    @Test
    public void rejectsAdditiveDesktopHighlightInEitherDirection() {
        assertFalse(DesktopTransitionSurfaceProbe.sameColor(
                0xFF151D21, 0xFF293134));
        assertFalse(DesktopTransitionSurfaceProbe.sameColor(
                0xFF293134, 0xFF151D21));
    }

    @Test
    public void recordsExternallyCapturedTransitionSamples() {
        final DesktopTransitionSurfaceProbe.Observation observation =
                DesktopTransitionSurfaceProbe.begin(
                        new DesktopTransitionSurfaceProbe.Reference(
                                DisplayCaptureSource.logical(0),
                                900,
                                500,
                                0xFF102030));

        observation.sample("front", 0xFF102030);
        observation.sample("first-frame", 0xFF606060);
        final DesktopTransitionSurfaceProbe.Result result =
                observation.finish();

        assertTrue(result.surfaceChanged);
        assertEquals(
                "[start:ff102030, front:ff102030, first-frame:ff606060]",
                result.samples.toString());
        assertEquals("", result.error);
    }
}
