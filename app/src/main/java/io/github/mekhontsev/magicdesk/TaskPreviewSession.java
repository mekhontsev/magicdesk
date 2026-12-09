package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Window previews for one presentation of the task overview. Each task is captured at most once
 * per presentation: repopulating the overview, as Alt+Tab does on every step, reuses the result.
 */
final class TaskPreviewSession<T> {
    private final Map<Integer, T> mPreviews = new HashMap<>();
    private final Set<Integer> mRequested = new HashSet<>();
    private boolean mClosed;

    /** The tasks not yet requested in this presentation, in the given order. */
    synchronized List<Integer> claim(final Iterable<Integer> taskIds) {
        final List<Integer> claimed = new ArrayList<>();
        if (mClosed) {
            return claimed;
        }
        for (final Integer taskId : taskIds) {
            if (mRequested.add(taskId)) {
                claimed.add(taskId);
            }
        }
        return claimed;
    }

    /** Records a preview; false when the presentation has already ended. */
    synchronized boolean publish(final int taskId, final T preview) {
        if (mClosed || preview == null) {
            return false;
        }
        mPreviews.put(Integer.valueOf(taskId), preview);
        return true;
    }

    synchronized T preview(final int taskId) {
        return mPreviews.get(Integer.valueOf(taskId));
    }

    synchronized boolean isOpen() {
        return !mClosed;
    }

    /** Ends the presentation: pending captures stop and late results are dropped. */
    synchronized void close() {
        mClosed = true;
        mPreviews.clear();
        mRequested.clear();
    }
}
