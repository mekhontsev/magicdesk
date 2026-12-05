package io.github.mekhontsev.magicdesk;

import android.view.SurfaceControl;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Waits for one compositor commit, not presentation or input readiness. */
final class FrameworkSurfaceCommit {
    private FrameworkSurfaceCommit() {}

    static void apply(final SurfaceControl.Transaction transaction, final String operation) {
        final CountDownLatch committed = new CountDownLatch(1);
        transaction.addTransactionCommittedListener(Runnable::run, committed::countDown);
        transaction.apply();
        try {
            // EVENT_WAIT: SurfaceFlinger commit; expiry rejects the operation.
            EventDrivenWaits.noteFrameworkWait(EventDrivenWaits.Reason.WINDOW_TRANSITION_COMMIT);
            if (!committed.await(2, TimeUnit.SECONDS)) {
                throw new IllegalStateException(operation + " commit timed out");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(operation + " commit interrupted", error);
        }
    }
}
