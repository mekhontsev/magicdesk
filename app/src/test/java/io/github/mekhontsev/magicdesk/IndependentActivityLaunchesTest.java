package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class IndependentActivityLaunchesTest {
    @Before
    @After
    public void clear() {
        IndependentActivityLaunches.clear();
    }

    @Test
    public void aLaunchAccountsForItsApplicationOnItsDisplayOnly() {
        IndependentActivityLaunches.note(0, "example.app", 1_000L);
        assertTrue(IndependentActivityLaunches.placed(0, "example.app", 2_000L));
        assertFalse(IndependentActivityLaunches.placed(0, "example.other", 2_000L));
        assertFalse(IndependentActivityLaunches.placed(3, "example.app", 2_000L));
    }

    @Test
    public void anUnresolvedLaunchAccountsForAnyApplication() {
        IndependentActivityLaunches.note(0, null, 1_000L);
        assertTrue(IndependentActivityLaunches.placed(0, "example.app", 2_000L));
        assertFalse(IndependentActivityLaunches.placed(3, "example.app", 2_000L));
    }

    @Test
    public void evidenceExpiresAfterTheActivityStartWindow() {
        IndependentActivityLaunches.note(0, "example.app", 1_000L);
        assertTrue(IndependentActivityLaunches.placed(0, "example.app", 9_000L));
        assertFalse(IndependentActivityLaunches.placed(0, "example.app", 9_001L));
    }

    @Test
    public void retainsOnlyTheMostRecentLaunches() {
        IndependentActivityLaunches.note(0, "example.oldest", 1_000L);
        for (int index = 0; index < 8; index++) {
            IndependentActivityLaunches.note(0, "example.app" + index, 1_000L + index);
        }
        assertFalse(IndependentActivityLaunches.placed(0, "example.oldest", 1_100L));
        assertTrue(IndependentActivityLaunches.placed(0, "example.app7", 1_100L));
    }
}
