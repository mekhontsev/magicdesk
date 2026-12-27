package io.github.mekhontsev.magicdesk;

import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** One client attempt. Admission, dispatch and process exit can race to finish it. */
final class HostedClientCommand implements CommandExecution.Completion {
    interface Starter {
        Closeable start(HostedClientCommand client);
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
    private final CommandExecution.Completion observer;
    private final HostedLaunchDiagnostics diagnostics;
    private final Runnable releaseClient;
    private final OperationResources.Slot cancellation;
    private OperationResources.Slot transfer;

    HostedClientCommand(OperationResources owner, String protocol, boolean startup, Result result) {
        this(owner, protocol, startup, result, null);
    }

    HostedClientCommand(OperationResources owner, String protocol, boolean startup, Result result,
            CommandExecution.Completion observer) {
        this(owner, protocol, startup, result, observer, null);
    }

    HostedClientCommand(OperationResources owner, String protocol, boolean startup, Result result,
            CommandExecution.Completion observer, HostedLaunchDiagnostics diagnostics) {
        this(owner, protocol, startup, result, observer, diagnostics, null);
    }

    HostedClientCommand(OperationResources owner, String protocol, boolean startup, Result result,
            CommandExecution.Completion observer, HostedLaunchDiagnostics diagnostics, Runnable releaseClient) {
        this.owner = owner;
        this.command = owner.reserve();
        this.protocol = protocol;
        this.startup = startup;
        this.result = result;
        this.observer = observer;
        this.diagnostics = startup ? diagnostics : null;
        this.releaseClient = releaseClient == null ? () -> { } : releaseClient;
        cancellation = observer == null ? null : owner.reserve();
        if (cancellation != null) cancellation.attach(() -> {
            if (finished.compareAndSet(false, true))
                observer.complete(-1, "", new java.util.concurrent.CancellationException("Graphical session closed"));
        });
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

    Closeable execute(CommandExecution commands, String command, String directory, String label,
            LinuxLaunchServices services) {
        var completion = services.observe(this);
        if (diagnostics == null) return commands.start(command, directory, label, null, completion);
        // Keep stderr separate while the client is running. Venus also consumes it at exit.
        return commands.start(command, directory, null, diagnostics, (result, error) ->
                completion.complete(result == null ? -1 : result.exitCode(),
                        result == null ? "" : result.stderr(), error));
    }

    @Override public void complete(int code, String output, Throwable failure) {
        if (!finished.compareAndSet(false, true)) return;
        if (diagnostics != null && failure == null) diagnostics.exited(code);
        ResourceCleanup.run(command::close, () -> { if (transfer != null) transfer.close(); },
                () -> publish(code, output, failure), releaseClient);
    }

    private void publish(int code, String output, Throwable failure) {
        if (observer != null) {
            cancellation.close();
            observer.complete(code, output, failure);
            // A tracked command's output and errors belong to the caller, not the public session catalog.
            if (!startup) return;
        }
        if (owner.isClosed()) return;
        if (failure == null && code != 0)
            failure = new IOException(protocol + " command exited (" + code + ")"
                    + (diagnostics == null && !output.isEmpty() ? ": " + output : ""));
        // A successful additional command changes neither launch state nor diagnostics.
        if (startup || failure != null) result.finished(startup, failure);
    }
}
