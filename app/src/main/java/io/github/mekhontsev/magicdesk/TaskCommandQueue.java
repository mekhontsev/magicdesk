package io.github.mekhontsev.magicdesk;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Serializes TaskRepository commands with phone-desktop recovery. */
final class TaskCommandQueue {
    private static volatile Thread sWorkerThread;
    private static final ExecutorService EXECUTOR =
            Executors.newSingleThreadExecutor(runnable -> {
                final Thread thread = new Thread(() -> {
                    sWorkerThread = Thread.currentThread();
                    runnable.run();
                }, "MagicDeskTasks");
                thread.setDaemon(true);
                return thread;
            });

    private TaskCommandQueue() {
    }

    static void execute(final Runnable operation) {
        EXECUTOR.execute(operation);
    }

    static <T> T call(final Operation<T> operation) {
        if (Thread.currentThread() == sWorkerThread) {
            return operation.run();
        }
        return AcceptedCommandResult.await(EXECUTOR.submit(operation::run));
    }

    interface Operation<T> {
        T run();
    }
}
