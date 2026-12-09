package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PointerLandingTest {
    @Test
    public void slamsAgainstTheArrivalEdgeFirst() {
        assertEquals(new PointerLanding.Move(-PointerLanding.SLAM, 0, false),
                new PointerLanding(DisplayArrangement.Edge.LEFT, 10, 2400).start());
        assertEquals(new PointerLanding.Move(0, PointerLanding.SLAM, false),
                new PointerLanding(DisplayArrangement.Edge.BOTTOM, 10, 2400).start());
    }

    @Test
    public void convergesUnderAConstantAccelerationAndStepsInward() {
        final PointerLanding landing = new PointerLanding(DisplayArrangement.Edge.LEFT, 700, 2400);
        landing.start();
        float along = 100;
        PointerLanding.Move move = landing.onPosition(Math.round(along));
        int steps = 0;
        while (!move.done()) {
            assertEquals("corrections run along the arrival edge", 0f, move.dx(), 0f);
            along += move.dy() * 2.5f; // Android multiplies relative motion
            move = landing.onPosition(Math.round(along));
            steps++;
        }
        assertTrue("converged in " + steps + " steps", steps <= 3);
        assertTrue(Math.abs(along - 700) <= PointerLanding.TOLERANCE);
        assertEquals("leaves the arrival strip", PointerLanding.INSET, move.dx(), 0f);
        assertNull(landing.onPosition(700));
    }

    @Test
    public void landsInsideSystemBarMarginsAtTheEndsOfAnEdge() {
        assertEquals(120, new PointerLanding(DisplayArrangement.Edge.LEFT, 0, 2400).target());
        assertEquals(2279, new PointerLanding(DisplayArrangement.Edge.LEFT, 2399, 2400).target());
        assertEquals(30, new PointerLanding(DisplayArrangement.Edge.TOP, 0, 600).target());
        assertEquals(900, new PointerLanding(DisplayArrangement.Edge.TOP, 900, 2400).target());
    }

    @Test
    public void timeoutAndStepLimitStillReleaseTheStrip() {
        final PointerLanding timedOut = new PointerLanding(DisplayArrangement.Edge.TOP, 50, 2400);
        timedOut.start();
        for (int push = 1; push < PointerLanding.MAX_PUSHES; push++) {
            assertEquals("an unanswered push repeats", new PointerLanding.Move(0, -PointerLanding.SLAM, false),
                    timedOut.onTimeout());
        }
        assertEquals(new PointerLanding.Move(0, PointerLanding.INSET, true), timedOut.onTimeout());
        assertTrue(!timedOut.reported());
        final PointerLanding answered = new PointerLanding(DisplayArrangement.Edge.TOP, 50, 2400);
        answered.start();
        answered.onPosition(400);
        assertEquals("after a report a timeout finishes", new PointerLanding.Move(0, PointerLanding.INSET, true),
                answered.onTimeout());
        final PointerLanding stuck = new PointerLanding(DisplayArrangement.Edge.RIGHT, 500, 2400);
        stuck.start();
        PointerLanding.Move move = null;
        for (int i = 0; i <= PointerLanding.MAX_STEPS; i++) move = stuck.onPosition(0);
        assertEquals(new PointerLanding.Move(-PointerLanding.INSET, 0, true), move);
    }
}
