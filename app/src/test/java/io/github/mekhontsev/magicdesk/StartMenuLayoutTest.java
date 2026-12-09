package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class StartMenuLayoutTest {
    @Test
    public void narrowPhoneAndDesktopHaveIndependentGridCapacity() {
        assertEquals(3, StartMenuLayout.columns(332, 100, 64, 4));
        assertEquals(5, StartMenuLayout.columns(532, 100, 64, 4));
        assertEquals(4, StartMenuLayout.columns(332, 88, 64, 4));
    }

    @Test
    public void keyboardResizeKeepsOneScrollableRow() {
        assertEquals(5, StartMenuLayout.rows(430, 72, 4));
        assertEquals(2, StartMenuLayout.rows(180, 72, 4));
        assertEquals(1, StartMenuLayout.rows(40, 72, 4));
    }

    @Test
    public void largeViewportUsesActualMeasuredCellAndViewport() {
        assertEquals(19, StartMenuLayout.columns(2000, 100, 64, 4));
        assertEquals(26, StartMenuLayout.rows(2000, 72, 4));
        assertEquals(3, StartMenuLayout.rows(430, 110, 4));
    }

    @Test
    public void unmeasuredViewportRemainsValid() {
        assertEquals(1, StartMenuLayout.columns(0, 100, 64, 4));
        assertEquals(1, StartMenuLayout.rows(0, 72, 4));
    }

    @Test
    public void largeIconsFitGridPaddingAndSearchRows() {
        assertEquals(3, StartMenuLayout.columns(332, 80, 84, 4));
        assertEquals(4, StartMenuLayout.columns(332, 80, 44, 4));
        assertEquals(1, StartMenuLayout.columns(30, 80, 84, 4));
        assertEquals(76, StartMenuLayout.rowHeight(64));
        assertEquals(58, StartMenuLayout.rowHeight(24));
    }

    @Test public void fittedRowsLeaveLessThanOneCellUnused() {
        for (int height = 72; height < 1800; height++) {
            int rows = StartMenuLayout.rows(height, 72, 4);
            int used = rows * 76 - 4;
            org.junit.Assert.assertTrue(used <= height && height - used < 76);
        }
    }

    @Test
    public void pagesFillTheViewportByHeightAndKeepHeadersWithTheirRows() {
        // header 20, tiles 100; viewport 250, gap 10.
        final int[] heights = {20, 100, 100, 20, 100, 100, 100};
        final boolean[] headers = {true, false, false, true, false, false, false};
        // Page 1: header+two rows = 240; the next header would end the page, so it moves on.
        assertEquals(java.util.List.of(0, 3, 6), StartMenuLayout.pageStarts(heights, headers, 250, 10));
        // A row taller than the viewport still gets a page of its own.
        assertEquals(java.util.List.of(0, 1), StartMenuLayout.pageStarts(new int[] {400, 400},
                new boolean[] {false, false}, 250, 10));
    }

    @Test public void aPageNeverHoldsOnlyHeaders() {
        // Before the first measurement a viewport can be smaller than one header and one row.
        assertEquals(java.util.List.of(0, 3, 4), StartMenuLayout.pageStarts(new int[] {30, 30, 100, 100, 100},
                new boolean[] {true, true, false, false, false}, 50, 10));
        // A trailing header without rows still ends the list.
        assertEquals(java.util.List.of(0, 1), StartMenuLayout.pageStarts(new int[] {100, 30},
                new boolean[] {false, true}, 100, 10));
    }
}
