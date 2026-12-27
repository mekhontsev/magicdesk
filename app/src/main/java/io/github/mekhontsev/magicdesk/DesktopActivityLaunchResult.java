package io.github.mekhontsev.magicdesk;

import android.os.SystemClock;

/** Typed launch handoff: an observed task, accepted ordinary window/command, or failure. */
final class DesktopActivityLaunchResult {
    enum Outcome {
        OBSERVED_TASK,
        UNMANAGED_ACCEPTED,
        DEFINITIVE_FAILURE,
        INDETERMINATE_FAILURE
    }

    /** A supplied completion owns result presentation, including failures. */
    interface Completion {
        default boolean beginDispatch() { return true; }
        void onComplete(DesktopActivityLaunchResult result);
    }

    static final class Awaiter implements Completion {
        private DesktopActivityLaunchResult mResult;
        private boolean mDispatched;

        @Override public synchronized boolean beginDispatch() {
            if (mResult != null || mDispatched) return false;
            mDispatched = true;
            return true;
        }

        @Override
        public synchronized void onComplete(
                final DesktopActivityLaunchResult result) {
            if (mResult != null) {
                return;
            }
            mResult = result == null
                    ? failed("launch completed without a result") : result;
            notifyAll();
        }

        synchronized DesktopActivityLaunchResult await(
                final long timeoutMillis) {
            if (timeoutMillis <= 0L) {
                throw new IllegalArgumentException(
                        "launch completion timeout must be positive");
            }
            final long started = SystemClock.uptimeMillis();
            while (mResult == null) {
                final long remaining = timeoutMillis - (SystemClock.uptimeMillis() - started);
                if (remaining <= 0L) {
                    break;
                }
                try {
                    // EVENT_WAIT: completion of this exact launch; expiry revokes a queued dispatch only.
                    EventDrivenWaits.await(
                            this,
                            EventDrivenWaits.Reason.ACTIVITY_LAUNCH_RESULT,
                            remaining);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    return expire("Activity launch wait was interrupted");
                }
            }
            return mResult == null ? expire("Activity launch completion timed out") : mResult;
        }

        private DesktopActivityLaunchResult expire(String message) {
            mResult = mDispatched ? indeterminateFailure(message) : failed(message + " before dispatch");
            return mResult;
        }
    }

    final Outcome outcome;
    final int taskId;
    final int displayId;
    final boolean reused;
    final String error;
    private final String localDetail;

    /** Only the UI may present command output. Keep it out of getMessage() and logs. */
    static final class Failure extends IllegalStateException {
        final String localDetail;

        private Failure(String message, String detail) {
            super(message);
            localDetail = detail;
        }
    }

    Failure asException() { return new Failure(error, localDetail); }

    private DesktopActivityLaunchResult(
            final Outcome outcome,
            final int taskId,
            final int displayId,
            final boolean reused,
            final String error,
            final String localDetail) {
        this.outcome = outcome;
        this.taskId = taskId;
        this.displayId = displayId;
        this.reused = reused;
        this.error = error == null ? "" : error;
        this.localDetail = localDetail;
        validate();
    }

    static DesktopActivityLaunchResult observedTask(
            final int taskId,
            final int displayId,
            final boolean reused) {
        return new DesktopActivityLaunchResult(
                Outcome.OBSERVED_TASK,
                taskId,
                displayId,
                reused,
                "", "");
    }

    static DesktopActivityLaunchResult unmanagedAccepted(
            final int displayId) {
        return new DesktopActivityLaunchResult(
                Outcome.UNMANAGED_ACCEPTED,
                -1,
                displayId,
                false,
                "", "");
    }

    static DesktopActivityLaunchResult failed(final Throwable error) {
        return failed(ShellAccess.usefulMessage(error));
    }

    static DesktopActivityLaunchResult failed(final String error) {
        return failed(error, "");
    }

    static DesktopActivityLaunchResult failed(String error, String localDetail) {
        return failure(Outcome.DEFINITIVE_FAILURE, error, localDetail);
    }

    private static DesktopActivityLaunchResult indeterminateFailure(
            final String error) {
        return failure(Outcome.INDETERMINATE_FAILURE, error, "");
    }

    private static DesktopActivityLaunchResult failure(
            final Outcome outcome,
            final String error,
            final String localDetail) {
        final String message = error == null || error.isBlank()
                ? "Activity launch failed" : error;
        return new DesktopActivityLaunchResult(
                outcome, -1, -1, false, message, localDetail);
    }

    boolean succeeded() {
        return outcome == Outcome.OBSERVED_TASK
                || outcome == Outcome.UNMANAGED_ACCEPTED;
    }

    boolean hasObservedTask() {
        return outcome == Outcome.OBSERVED_TASK;
    }

    boolean isDefinitiveFailure() {
        return outcome == Outcome.DEFINITIVE_FAILURE;
    }

    private void validate() {
        if (outcome == null) {
            throw new IllegalArgumentException("launch outcome is required");
        }
        if (outcome == Outcome.OBSERVED_TASK) {
            if (taskId < 0 || displayId < 0 || !error.isEmpty()) {
                throw new IllegalArgumentException(
                        "observed launch requires task and display ids");
            }
            return;
        }
        if (outcome == Outcome.UNMANAGED_ACCEPTED) {
            if (taskId >= 0 || displayId < 0 || reused || !error.isEmpty()) {
                throw new IllegalArgumentException(
                        "invalid unmanaged Activity acceptance");
            }
            return;
        }
        if (taskId >= 0 || displayId >= 0 || reused || error.isEmpty()) {
            throw new IllegalArgumentException("invalid Activity launch failure");
        }
    }
}
