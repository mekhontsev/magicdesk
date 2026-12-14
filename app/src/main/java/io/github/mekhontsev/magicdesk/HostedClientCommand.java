package io.github.mekhontsev.magicdesk;

import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** One client attempt. Admission, dispatch and process exit can race to finish it. */
final class HostedClientCommand implements CommandExecution.Completion {
    interface Starter {
        Closeable start(CommandExecution.Completion completion);
    }

    interface Result {
        void finished(boolean startup, Throwable failure);
    }

    private final OperationResources owner;
    private final OperationResources.Slot command;
    private final AtomicBoolean finished = new AtomicBoolean();
    private final String protocol;
    private final boolean startup;
    private final Result result;
    private OperationResources.Slot transfer;

    HostedClientCommand(OperationResources owner, String protocol, boolean startup, Result result) {
        this.owner = owner;
        this.command = owner.reserve();
        this.protocol = protocol;
        this.startup = startup;
        this.result = result;
    }

    /** Register before dispatch. A refused transfer cancels the command, and vice versa. */
    void handoff(Closeable channel, CompletionStage<Void> delivered) {
        transfer = owner.reserve();
        transfer.attach(channel);
        delivered.whenComplete((ignored, failure) -> {
            if (failure != null) failed(failure);
            else transfer.close();
        });
    }

    void start(Executor worker, Starter starter) {
        try {
            worker.execute(() -> {
                if (finished.get() || owner.isClosed()) return;
                try { command.attach(starter.start(this)); }
                catch (RuntimeException error) { failed(error); }
            });
        } catch (RuntimeException error) { failed(error); }
    }

    void failed(Throwable failure) { complete(-1, "", failure); }

    @Override public void complete(int code, String output, Throwable failure) {
        if (!finished.compareAndSet(false, true)) return;
        ResourceCleanup.run(command::close, () -> { if (transfer != null) transfer.close(); },
                () -> publish(code, output, failure));
    }

    private void publish(int code, String output, Throwable failure) {
        if (owner.isClosed()) return;
        if (failure == null && code != 0)
            failure = new IOException(protocol + " command exited (" + code + "): " + output);
        // A successful additional command changes neither launch state nor diagnostics.
        if (startup || failure != null) result.finished(startup, failure);
    }
}
