package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.graphics.Rect;

import org.junit.Test;

public final class NativeWindowBoundsControllerTest {
    private static final Rect DISPLAY = rect(0, 0, 1920, 1080);
    private static final Rect WORK_AREA = rect(0, 0, 1920, 1016);
    private static final Rect PHONE_STABLE_AREA = rect(0, 125, 1216, 2623);
    private static final Rect PHONE_WORK_AREA = rect(0, 125, 1216, 2454);

    @Test
    public void halfAndQuarterSnapsPartitionTheUsableWorkArea() {
        final Rect area = rect(13, 125, 1216, 2454);
        assertBounds(NativeWindowBoundsController.snappedBounds(area, true, -1),
                13, 125, 614, 1289);
        assertBounds(NativeWindowBoundsController.snappedBounds(area, true, 0),
                13, 125, 614, 2454);
        assertBounds(NativeWindowBoundsController.snappedBounds(area, true, 1),
                13, 1289, 614, 2454);
        assertBounds(NativeWindowBoundsController.snappedBounds(area, false, -1),
                614, 125, 1216, 1289);
        assertBounds(NativeWindowBoundsController.snappedBounds(area, false, 0),
                614, 125, 1216, 2454);
        assertBounds(NativeWindowBoundsController.snappedBounds(area, false, 1),
                614, 1289, 1216, 2454);
        assertBounds(area, 13, 125, 1216, 2454);
    }

    @Test
    public void nativeLeftSnapUsesTaskbarWorkArea() {
        assertBounds(
                NativeWindowBoundsController.correctNativeCaptionSnapBounds(
                        rect(0, 0, 960, 1080),
                        DISPLAY,
                        WORK_AREA),
                0, 0, 960, 1016);
    }

    @Test
    public void nativeRightSnapUsesTaskbarWorkArea() {
        assertBounds(
                NativeWindowBoundsController.correctNativeCaptionSnapBounds(
                        rect(960, 0, 1920, 1080),
                        DISPLAY,
                        WORK_AREA),
                960, 0, 1920, 1016);
    }

    @Test
    public void fullStableHeightPreservesHorizontalBounds() {
        assertBounds(
                NativeWindowBoundsController.correctNativeCaptionSnapBounds(
                        rect(0, 125, 715, 2623),
                        PHONE_STABLE_AREA,
                        PHONE_WORK_AREA),
                0, 125, 715, 2454);
        assertBounds(
                NativeWindowBoundsController.correctNativeCaptionSnapBounds(
                        rect(608, 125, 1323, 2623),
                        PHONE_STABLE_AREA,
                        PHONE_WORK_AREA),
                608, 125, 1323, 2454);
        assertBounds(
                NativeWindowBoundsController.correctNativeCaptionSnapBounds(
                        rect(137, 125, 1048, 2623),
                        PHONE_STABLE_AREA,
                        PHONE_WORK_AREA),
                137, 125, 1048, 2454);
    }

    @Test
    public void existingWorkAreaSnapNeedsNoCorrection() {
        assertNull(
                NativeWindowBoundsController.correctNativeCaptionSnapBounds(
                        rect(0, 0, 960, 1016),
                        DISPLAY,
                        WORK_AREA));
    }

    @Test
    public void arbitraryResizeIsNotTreatedAsNativeSnap() {
        assertNull(
                NativeWindowBoundsController.correctNativeCaptionSnapBounds(
                        rect(0, 80, 960, 1080),
                        DISPLAY,
                        WORK_AREA));
        assertNull(
                NativeWindowBoundsController.correctNativeCaptionSnapBounds(
                        rect(100, 0, 1000, 1060),
                        DISPLAY,
                        WORK_AREA));
    }

    @Test
    public void windowsKeepTheirArrangementWhenTheWorkAreaChanges() {
        final Rect bottomBar = rect(0, 0, 1920, 1016);
        final Rect topBar = rect(0, 64, 1920, 1080);
        assertBounds(NativeWindowBoundsController.followWorkAreaBounds(
                rect(0, 0, 1920, 1016), bottomBar, topBar), 0, 64, 1920, 1080);
        assertBounds(NativeWindowBoundsController.followWorkAreaBounds(
                rect(960, 0, 1920, 1016), bottomBar, topBar), 960, 64, 1920, 1080);
        assertBounds(NativeWindowBoundsController.followWorkAreaBounds(
                rect(0, 508, 960, 1016), bottomBar, topBar), 0, 572, 960, 1080);
        // Spanning one axis, like a vertically maximized window, keeps the other.
        assertBounds(NativeWindowBoundsController.followWorkAreaBounds(
                rect(300, 0, 1200, 1016), bottomBar, topBar), 300, 64, 1200, 1080);
        // A window the bar would now cover moves; one larger than the new area shrinks to it.
        assertBounds(NativeWindowBoundsController.followWorkAreaBounds(
                rect(300, 0, 1200, 700), bottomBar, topBar), 300, 64, 1200, 764);
        assertBounds(NativeWindowBoundsController.followWorkAreaBounds(
                rect(0, 100, 1900, 900), bottomBar, rect(200, 64, 1920, 1080)), 200, 100, 1920, 900);
        // A window that still fits, one left partly outside and an unchanged area stay.
        assertNull(NativeWindowBoundsController.followWorkAreaBounds(
                rect(300, 200, 1200, 700), bottomBar, topBar));
        assertNull(NativeWindowBoundsController.followWorkAreaBounds(
                rect(-100, 0, 800, 600), bottomBar, topBar));
        assertNull(NativeWindowBoundsController.followWorkAreaBounds(
                rect(0, 0, 1920, 1016), bottomBar, rect(0, 0, 1920, 1016)));
        assertBounds(NativeWindowBoundsController.moveIntoWorkArea(
                rect(300, 0, 1200, 700), bottomBar, topBar), 300, 64, 1200, 764);
        assertNull(NativeWindowBoundsController.moveIntoWorkArea(
                rect(300, 100, 1200, 700), bottomBar, topBar));
        assertNull(NativeWindowBoundsController.moveIntoWorkArea(
                rect(-100, 0, 800, 600), bottomBar, topBar));
    }

    private static void assertBounds(
            final Rect actual,
            final int left,
            final int top,
            final int right,
            final int bottom) {
        assertEquals(left, actual.left);
        assertEquals(top, actual.top);
        assertEquals(right, actual.right);
        assertEquals(bottom, actual.bottom);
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
}
