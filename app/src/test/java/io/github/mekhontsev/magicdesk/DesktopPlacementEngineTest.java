package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

public final class DesktopPlacementEngineTest {
    @Test
    public void preservesSparsePreferredCells() {
        final Map<String, DesktopPlacement> result =
                DesktopPlacementEngine.arrange(
                        Arrays.asList(
                                request("first", 3, 1),
                                request("second", 0, 2)),
                        4,
                        3);

        assertEquals(new DesktopPlacement(3, 1, 1, 1), result.get("first"));
        assertEquals(new DesktopPlacement(0, 2, 1, 1), result.get("second"));
    }

    @Test
    public void resolvesCollisionsWithoutMovingPlacedItem() {
        final Map<String, DesktopPlacement> result =
                DesktopPlacementEngine.arrange(
                        Arrays.asList(
                                request("first", 1, 1),
                                request("second", 1, 1)),
                        3,
                        3);

        assertEquals(new DesktopPlacement(1, 1, 1, 1), result.get("first"));
        assertFalse(result.get("first").intersects(result.get("second")));
    }

    @Test
    public void keepsWidgetSpanInsideViewport() {
        final Map<String, DesktopPlacement> result =
                DesktopPlacementEngine.arrange(
                        Collections.singletonList(
                                new DesktopPlacementEngine.Request(
                                        "widget",
                                        2,
                                        2,
                                        new DesktopPlacement(3, 2, 2, 2))),
                        4,
                        3);

        assertEquals(new DesktopPlacement(2, 1, 2, 2), result.get("widget"));
    }

    @Test
    public void oversizedPreferredCoordinatesReflowInsideGrid() {
        final Map<String, DesktopPlacement> result =
                DesktopPlacementEngine.arrange(
                        Collections.singletonList(request(
                                "item", Integer.MAX_VALUE, Integer.MAX_VALUE)),
                        3,
                        2);

        assertEquals(new DesktopPlacement(2, 1, 1, 1), result.get("item"));
    }

    @Test
    public void nearestCellDistanceDoesNotOverflow() {
        assertEquals(
                new DesktopPlacement(0, 0, 1, 1),
                DesktopPlacementEngine.findNearestFree(
                        Collections.emptyList(), 3, 2, 1, 1,
                        Integer.MIN_VALUE, Integer.MIN_VALUE));
    }

    @Test
    public void omitsItemsWhenGridIsFull() {
        final Map<String, DesktopPlacement> result =
                DesktopPlacementEngine.arrange(
                        Arrays.asList(
                                request("first", 0, 0),
                                request("second", 0, 0)),
                        1,
                        1);

        assertEquals(new DesktopPlacement(0, 0, 1, 1), result.get("first"));
        assertNull(result.get("second"));
    }

    @Test public void exactPlacementNeedsOneOccupancyCheckEvenOutsideTheGrid() {
        int[] checks = {0};
        Iterable<DesktopPlacement> empty = () -> {
            checks[0]++;
            return Collections.emptyIterator();
        };
        assertEquals(new DesktopPlacement(75,59,5,1), DesktopPlacementEngine.findNearestFree(
                empty,80,60,5,1,Integer.MAX_VALUE,60));
        assertEquals(1, checks[0]);
        assertEquals(1, DesktopPlacementEngine.arrange(Collections.singletonList(request("item",7,8)),
                65536,65536).size());
    }

    @Test public void collisionsPreserveExhaustiveRowMajorNearestMatch() {
        var random = new java.util.Random(1234);
        for (int i=0; i<1000; i++) {
            int w=1+random.nextInt(7), h=1+random.nextInt(6);
            int sx=1+random.nextInt(w), sy=1+random.nextInt(h);
            int x=random.nextInt(w+6)-3, y=random.nextInt(h+6)-3;
            var occupied = new java.util.ArrayList<DesktopPlacement>();
            for (int j=random.nextInt(8); j>0; j--) occupied.add(
                    new DesktopPlacement(random.nextInt(w),random.nextInt(h),1+random.nextInt(3),1+random.nextInt(2)));
            int distance = Integer.MAX_VALUE;
            DesktopPlacement best = null;
            for (int row=0;row<=h-sy;row++) for (int col=0;col<=w-sx;col++) {
                var trial=new DesktopPlacement(col,row,sx,sy);
                int d=Math.abs(col-x)+Math.abs(row-y);
                if (d<distance && occupied.stream().noneMatch(trial::intersects)) {
                    best=trial; distance=d;
                }
            }
            assertEquals(best,DesktopPlacementEngine.findNearestFree(occupied,w,h,sx,sy,x,y));
        }
    }

    private static DesktopPlacementEngine.Request request(
            final String id,
            final int column,
            final int row) {
        return new DesktopPlacementEngine.Request(
                id, 1, 1, new DesktopPlacement(column, row, 1, 1));
    }
}
