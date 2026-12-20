package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import org.json.JSONException;
import org.json.JSONObject;

/** One command owns a persistent shell from admission to completion, including worker handoff. */
final class AutomationConsoleCommands implements AutoCloseable {
    final ShellCommandSession shell;
    private boolean closed, busy;
    private volatile boolean cancelled;
    private AutomationOperations.Attempt active;

    AutomationConsoleCommands(ShellCommandSession shell) {
        this.shell = shell;
    }

    synchronized JSONObject describe(JSONObject data) throws JSONException {
        data.put("busy", busy);
        if (active != null) data.put("activeOperationId", active.id);
        return data;
    }

    private void requireIdle() {
        if (closed) throw new IllegalArgumentException("console session closed");
        if (busy) throw new IllegalArgumentException("console already has a command in progress");
    }

    private synchronized void release() {
        busy = cancelled = false;
        active = null;
    }

    ShellCommandOutput.Result execute(String command, ShellCommandOutput.Sink sink) throws IOException {
        synchronized (this) {
            requireIdle();
            busy = true;
        }
        try { return shell.execute(command, sink, () -> cancelled); }
        finally { release(); }
    }

    void submit(String sessionId, String id, String command, AutomationOperations operations, Executor worker) {
        final AutomationOperations.Attempt receipt;
        synchronized (this) {
            requireIdle();
            active = receipt = operations.begin("console.execute", sessionId, id);
            busy = true;
        }
        try {
            worker.execute(() -> {
                ShellCommandOutput.Result result = null;
                Throwable failure = null;
                try { result = shell.execute(command, null, () -> cancelled); }
                catch (IOException | RuntimeException error) { failure = error; }
                synchronized (this) {
                    if (result != null) receipt.complete(result.exitCode(), result.output(), null, result.workingDirectory());
                    else receipt.complete(-1, failure instanceof ShellCommandOutput.Failure f ? f.stderr : "",
                            cancelled ? new CancellationException("console command cancelled") : failure);
                    release();
                }
            });
        } catch (RuntimeException error) {
            receipt.complete(-1, "", error);
            release();
            throw error;
        }
    }

    synchronized void cancel(String id) {
        if (id != null && (active == null || !active.id.equals(id)))
            throw new IllegalArgumentException("operation is not current in this console");
        if (busy) cancelled = true;
        shell.cancelCurrentCommand();
    }

    @Override public synchronized void close() {
        closed = cancelled = true;
        shell.close();
    }
}
