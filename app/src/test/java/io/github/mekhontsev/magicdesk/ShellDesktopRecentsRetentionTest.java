package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

/**
 * Android trims a home-display task behind HOME that recents excludes or no longer shows, closing
 * it; every Desktop window sits there while the desktop is shown or the window is minimized. The
 * Desktop keeps its windows of the home display out of trimming while it owns them, and returns
 * them to Android's policy when they leave it.
 */
public final class ShellDesktopRecentsRetentionTest {
    private static final int HOME_DISPLAY = 0;
    private static final int OTHER_DISPLAY = 4;
    private static final int HOST = 40;

    private final FakeFramework mFramework = new FakeFramework();
    private final ShellDesktopRecentsRetention mRetention =
            new ShellDesktopRecentsRetention(mFramework);

    @Test public void theWindowsOfTheHomeDisplayAreKeptButNotItsHost() throws Exception {
        mFramework.tasks.addAll(List.of(HOST, 41, 42));

        retain(HOME_DISPLAY, HOST, 41, 42);

        assertEquals(List.of("41=kept, 42=kept"), mFramework.changes);
    }

    @Test public void anUnchangedTargetChangesNothing() throws Exception {
        mFramework.tasks.addAll(List.of(41, 42));
        retain(HOME_DISPLAY, 41, 42);

        retain(HOME_DISPLAY, 41, 42);

        assertEquals(1, mFramework.changes.size());
        assertEquals(1, mFramework.lookups);
    }

    @Test public void anotherDisplayKeepsNoWindow() throws Exception {
        mFramework.tasks.add(41);

        retain(OTHER_DISPLAY, 41);

        assertEquals(List.of(), mFramework.changes);
        assertEquals(0, mFramework.lookups);
    }

    @Test public void aWindowThatLeavesTheDesktopIsTrimmableAgain() throws Exception {
        mFramework.tasks.addAll(List.of(41, 42));
        retain(HOME_DISPLAY, 41, 42);

        retain(HOME_DISPLAY, 42, 43);

        assertEquals(List.of("41=kept, 42=kept", "41=trimmable"), mFramework.changes);
    }

    @Test public void aDesktopThatMovesToAnotherDisplayReleasesItsWindows() throws Exception {
        mFramework.tasks.addAll(List.of(41, 42));
        retain(HOME_DISPLAY, 41, 42);

        retain(OTHER_DISPLAY, 41, 42);

        assertEquals(List.of("41=kept, 42=kept", "41=trimmable, 42=trimmable"),
                mFramework.changes);
    }

    @Test public void closingReturnsEveryWindowAndKeepsNoLaterOne() throws Exception {
        mFramework.tasks.addAll(List.of(41, 42, 43));
        retain(HOME_DISPLAY, 41, 42);

        mRetention.close();
        retain(HOME_DISPLAY, 43);

        assertEquals(List.of("41=kept, 42=kept", "41=trimmable, 42=trimmable"),
                mFramework.changes);
    }

    @Test public void aWindowThatIsNoTaskYetIsKeptWithTheNextTarget() throws Exception {
        mFramework.tasks.add(41);
        retain(HOME_DISPLAY, 41, 42);

        mFramework.tasks.add(42);
        retain(HOME_DISPLAY, 41, 42, 43);

        assertEquals(List.of("41=kept", "42=kept"), mFramework.changes);
    }

    @Test public void aWindowThatIsGoneNeedsNoRelease() throws Exception {
        mFramework.tasks.addAll(List.of(41, 42));
        retain(HOME_DISPLAY, 41, 42);

        mFramework.tasks.remove(41);
        retain(HOME_DISPLAY, 42);
        mFramework.tasks.add(41);
        retain(HOME_DISPLAY);

        assertEquals(List.of("41=kept, 42=kept", "42=trimmable"), mFramework.changes);
    }

    @Test public void aRefusedChangeIsTriedAgainWithTheNextTarget() throws Exception {
        mFramework.tasks.addAll(List.of(41, 42));
        mFramework.refusals = 1;
        mRetention.target(HOME_DISPLAY, new int[] {41}, HOST);

        assertThrows(ReflectiveOperationException.class, mRetention::apply);
        mRetention.apply();
        assertEquals(List.of(), mFramework.changes);

        retain(HOME_DISPLAY, 41, 42);
        assertEquals(List.of("41=kept, 42=kept"), mFramework.changes);
    }

    @Test public void androidWithoutTheExemptionIsLeftAlone() throws Exception {
        mFramework.supported = false;
        mFramework.tasks.add(41);

        retain(HOME_DISPLAY, 41);

        assertEquals(List.of(), mFramework.changes);
        assertEquals(0, mFramework.lookups);
    }

    @Test public void onlyTheHomeDisplaysWindowsAreTargeted() {
        assertArrayEquals(new int[] {41, 42},
                ShellDesktopRecentsRetention.retainedTaskIds(HOME_DISPLAY,
                        new int[] {HOST, -1, 41, 42}, HOST));
        assertArrayEquals(new int[0],
                ShellDesktopRecentsRetention.retainedTaskIds(OTHER_DISPLAY,
                        new int[] {41}, HOST));
        assertArrayEquals(new int[0],
                ShellDesktopRecentsRetention.retainedTaskIds(HOME_DISPLAY, null, HOST));
    }

    private void retain(final int displayId, final int... taskIds) throws Exception {
        mRetention.target(displayId, taskIds, HOST);
        mRetention.apply();
    }

    private static final class FakeFramework implements ShellDesktopRecentsRetention.Framework {
        final Set<Integer> tasks = new HashSet<>();
        final List<String> changes = new ArrayList<>();
        boolean supported = true;
        int refusals;
        int lookups;

        @Override public boolean supported() {
            return supported;
        }

        @Override public Map<Integer, Object> taskTokens(final Set<Integer> taskIds) {
            lookups++;
            final Map<Integer, Object> tokens = new LinkedHashMap<>();
            for (final Integer taskId : taskIds) {
                if (tasks.contains(taskId)) {
                    tokens.put(taskId, Integer.toString(taskId));
                }
            }
            return tokens;
        }

        @Override public void setTrimmable(final Map<Object, Boolean> trimmable)
                throws ReflectiveOperationException {
            if (refusals > 0) {
                refusals--;
                throw new ReflectiveOperationException("refused");
            }
            final List<String> change = new ArrayList<>();
            trimmable.forEach((token, value) ->
                    change.add(token + "=" + (value ? "trimmable" : "kept")));
            changes.add(String.join(", ", change));
        }
    }
}
