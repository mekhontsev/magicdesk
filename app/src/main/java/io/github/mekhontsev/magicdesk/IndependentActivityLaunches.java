package io.github.mekhontsev.magicdesk;

import android.os.SystemClock;

import java.util.ArrayDeque;

/**
 * Recent activity launches that MagicDesk placed outside a Desktop workspace on purpose.
 *
 * <p>Desktop adopts a new task that a captionless window appears to start. A task that an ordinary
 * launch requested on the same display is the requested placement, not such a start. The evidence
 * is kept only across the normal activity-start window, so an unmatched launch never affects a
 * later task.
 */
final class IndependentActivityLaunches {
    private static final long LIFETIME_MILLIS = 8_000L;
    private static final int MAX_LAUNCHES = 8;

    private record Launch(int displayId, String packageName, long uptimeMillis) { }

    private static final ArrayDeque<Launch> LAUNCHES = new ArrayDeque<>();

    private IndependentActivityLaunches() {
    }

    /** Records a launch of {@code packageName}, or of an unresolved application when null. */
    static void note(final int displayId, final String packageName) {
        note(displayId, packageName, SystemClock.uptimeMillis());
    }

    static synchronized void note(final int displayId, final String packageName, final long now) {
        prune(now);
        while (LAUNCHES.size() >= MAX_LAUNCHES) LAUNCHES.removeFirst();
        LAUNCHES.addLast(new Launch(displayId, packageName, now));
    }

    static boolean placed(final TaskRepository.TaskEntry task) {
        return placed(task.displayId, task.packageName, SystemClock.uptimeMillis());
    }

    static synchronized boolean placed(final int displayId, final String packageName, final long now) {
        prune(now);
        for (final Launch launch : LAUNCHES) {
            if (launch.displayId() == displayId
                    && (launch.packageName() == null || launch.packageName().equals(packageName))) {
                return true;
            }
        }
        return false;
    }

    static synchronized void clear() {
        LAUNCHES.clear();
    }

    private static void prune(final long now) {
        while (!LAUNCHES.isEmpty() && now - LAUNCHES.peekFirst().uptimeMillis() > LIFETIME_MILLIS) {
            LAUNCHES.removeFirst();
        }
    }
}
