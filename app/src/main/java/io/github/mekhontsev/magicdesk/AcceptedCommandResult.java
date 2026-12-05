package io.github.mekhontsev.magicdesk;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/** A synchronous owner may release its operation's resources only after the worker is done. */
final class AcceptedCommandResult {
    private AcceptedCommandResult() {}

    static <T> T await(final Future<T> accepted) {
        boolean interrupted = false;
        try {
            for (;;) {
                try {
                    // EVENT_WAIT: terminal worker result; interrupting the waiter does not cancel the command.
                    return accepted.get();
                } catch (InterruptedException error) {
                    interrupted = true;
                }
            }
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof RuntimeException failure) throw failure;
            if (cause instanceof Error failure) throw failure;
            throw new IllegalStateException("command execution failed", cause);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
