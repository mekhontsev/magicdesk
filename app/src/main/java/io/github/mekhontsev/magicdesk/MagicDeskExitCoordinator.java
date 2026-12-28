package io.github.mekhontsev.magicdesk;

import java.util.concurrent.atomic.AtomicBoolean;

/** Runs desktop cleanup in order without allowing one failed step to block exit. */
final class MagicDeskExitCoordinator {
    enum Step {
        RESTORE_HARDWARE,
        RESTORE_PHONE_SCREEN,
        CLOSE_DESKTOP,
        CLEAN_PHONE_TASKS,
        RELEASE_PROJECTION
    }

    interface Callback {
        void onComplete(boolean success);
    }

    interface AsyncStep {
        void run(Callback callback);
    }

    interface Operations {
        void restoreHardware(Callback callback);

        void restorePhoneScreen(Callback callback);

        void closeDesktop(Callback callback);

        void cleanPhoneTasks(Callback callback);

        void releaseProjection(Callback callback);

        void finishExit();
    }

    interface FailureListener {
        void onFailure(Step step, Throwable error);
    }

    private final Operations mOperations;
    private final FailureListener mFailures;

    MagicDeskExitCoordinator(
            final Operations operations,
            final FailureListener failures) {
        mOperations = operations;
        mFailures = failures;
    }

    void start() {
        runStep(
                Step.CLOSE_DESKTOP,
                mOperations::closeDesktop,
                () -> runStep(
                        Step.RESTORE_HARDWARE,
                        mOperations::restoreHardware,
                        () -> runStep(
                                Step.RESTORE_PHONE_SCREEN,
                                mOperations::restorePhoneScreen,
                                () -> runStep(
                                        Step.CLEAN_PHONE_TASKS,
                                        mOperations::cleanPhoneTasks,
                                        this::releaseProjection))));
    }

    private void releaseProjection() {
        runStep(Step.RELEASE_PROJECTION, mOperations::releaseProjection, mOperations::finishExit);
    }

    private void runStep(
            final Step step,
            final AsyncStep operation,
            final Runnable continuation) {
        final AtomicBoolean completed = new AtomicBoolean();
        try {
            operation.run(success -> finishStep(completed, step, success, null, continuation));
        } catch (RuntimeException error) {
            finishStep(completed, step, false, error, continuation);
        }
    }

    private void finishStep(AtomicBoolean completed, Step step, boolean success, Throwable failure,
            Runnable continuation) {
        if (!completed.compareAndSet(false, true)) return;
        try {
            if (!success) mFailures.onFailure(step, failure);
        } finally {
            continuation.run();
        }
    }
}
