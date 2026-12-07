package io.github.mekhontsev.magicdesk;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;

/** Shared background ownership for explicit guest CLI operations, independent of MCP connections. */
final class GuestEnvironmentOperations {
    private static GuestEnvironmentOperations current;
    private final LinkedHashMap<String, Operation> operations = new LinkedHashMap<>();
    private boolean closed;
    private static final int MAX_ACTIVE = 4, MAX_HISTORY = 64;
    private final java.util.concurrent.ExecutorService workers;

    GuestEnvironmentOperations(java.util.concurrent.ExecutorService workers) { this.workers = workers; }

    static synchronized GuestEnvironmentOperations get() {
        if (current == null) current = new GuestEnvironmentOperations(Executors.newFixedThreadPool(MAX_ACTIVE,
                action -> new Thread(action, "GuestEnvironmentOperation")));
        return current;
    }

    static synchronized void closeCurrent() {
        if (current == null) return;
        var retiring = current;
        current = null;
        retiring.close();
    }

    private void close() {
        final List<Operation> pending;
        synchronized (this) { closed = true; pending = List.copyOf(operations.values()); workers.shutdown(); }
        ResourceCleanup.all(pending, Operation::cancel, null);
    }

    static String read(CommandExecution execution, String library, String... arguments) throws IOException {
        return read(execution, library, null, arguments);
    }

    static String read(CommandExecution execution, String library, android.os.CancellationSignal cancellation,
            String... arguments) throws IOException {
        return readCommand(execution, inLibrary(GuestEnvironmentCatalog.command(arguments), library), cancellation);
    }

    static String readAndroid(CommandExecution execution, String library, String... arguments) throws IOException {
        return readCommand(execution, inLibrary(androidCommand(arguments), library), null);
    }

    private static String androidCommand(String... arguments) {
        return "magicdesk linux " + String.join(" ", java.util.Arrays.stream(arguments).map(ShellCommandLine::quote).toList());
    }

    private static String readCommand(CommandExecution execution, String command, android.os.CancellationSignal cancellation) throws IOException {
        requireGuest(execution);
        try (var session = execution.session("")) {
            if (cancellation != null) cancellation.setOnCancelListener(session::close);
            try {
                var output = new java.io.ByteArrayOutputStream();
                var result = session.execute(command, (bytes, offset, count) -> {
                    if (count > GuestCommandReply.JSON_LIMIT - output.size()) throw new IOException("Guest result exceeds size limit");
                    output.write(bytes, offset, count);
                });
                if (result.exitCode() != 0) throw new IOException(result.stderr());
                return output.toString(StandardCharsets.UTF_8).trim();
            } finally {
                if (cancellation != null) cancellation.setOnCancelListener(null);
            }
        }
    }

    JSONObject start(JSONArray values, String library, CommandExecution execution) throws Exception {
        requireGuest(execution);
        if (values.length() == 0 || values.length() > 256) throw new IllegalArgumentException("Invalid guest arguments");
        String[] arguments = new String[values.length()];
        int size = 0;
        for (int i = 0; i < arguments.length; ++i) {
            arguments[i] = values.getString(i);
            if (arguments[i].indexOf('\0') >= 0 || (size += arguments[i].length()) > 65536)
                throw new IllegalArgumentException("Invalid guest arguments");
        }
        if (!List.of("install", "restore", "backup", "remove", "prune", "dns", "resolver", "exec", "run").contains(arguments[0]))
            throw new IllegalArgumentException("Unsupported background guest operation");
        String command = inLibrary(arguments[0].equals("dns") ? androidCommand(arguments)
                : GuestEnvironmentCatalog.command(arguments), library);
        return submit(() -> new Operation(command, execution.backend, execution.uid,
                arguments[0].equals("exec") || arguments[0].equals("run"), execution.session("")), execution);
    }

    synchronized JSONObject submit(java.util.function.Supplier<Operation> create, CommandExecution execution) throws Exception {
        if (closed) throw new IOException("Guest operations are closed");
        if (operations.values().stream().filter(value -> !value.done).count() >= MAX_ACTIVE)
            throw new IOException("Too many active guest operations");
        final Operation operation = create.get();
        final JSONObject receipt;
        try {
            receipt = operation.snapshot();
            operations.put(operation.id, operation);
            workers.execute(() -> operation.run(execution));
        } catch (Exception | Error failure) {
            operations.remove(operation.id);
            ResourceCleanup.all(List.of(operation.resources), OperationResources::close, failure);
            throw failure;
        }
        if (operations.size() > MAX_HISTORY) {
            String oldest = operations.entrySet().stream().filter(entry -> entry.getValue().done).findFirst().orElseThrow().getKey();
            operations.remove(oldest);
        }
        return receipt;
    }

    synchronized Operation require(String id) throws IOException {
        Operation result = operations.get(id);
        if (result == null) throw new IOException("Guest operation not found or no longer retained");
        return result;
    }

    private static void requireGuest(CommandExecution execution) throws IOException {
        execution.requireCurrent();
        if (execution.backend == DesktopExecBackend.TERMUX) throw new IOException("Shroot requires User or Shell");
        GuestLaunchPlan.requireIdentity(execution.uid);
    }

    private static String inLibrary(String command, String library) {
        return library.isEmpty() ? command : "SHROOT_LIBRARY="
                + ShellCommandLine.quote(GuestEnvironment.absolute(library, "environment library")) + " " + command;
    }

    static final class Operation {
        final String id = "guest-" + UUID.randomUUID();
        final String command;
        final int uid;
        final DesktopExecBackend backend;
        final boolean playback;
        final OperationResources resources = new OperationResources();
        final OperationResources.Slot audioSlot;
        final ShellCommandSession session;
        final byte[] tail = new byte[65536];
        int next;
        long bytes, revision;
        volatile boolean done;
        boolean cancellation;
        Integer exitCode;
        String error = "";

        Operation(String command, DesktopExecBackend backend, int uid, boolean playback, ShellCommandSession session) {
            this.command = command; this.uid = uid; this.playback = playback;
            this.backend = backend;
            this.session = session;
            audioSlot = playback ? resources.reserve() : null;
            // Release the command before its audio service, including during partial startup.
            resources.reserve().attach(session::close);
        }

        void run(CommandExecution execution) {
            try {
                if (resources.isClosed()) return;
                requireGuest(execution);
                String environment = "";
                if (playback) {
                    var context = MagicDeskApplication.applicationContext();
                    var audio = LinuxAudio.prepare(context, execution);
                    audioSlot.attach(audio);
                    environment = audio.exports();
                }
                var result = session.execute(ShellCommandLine.quote(AndroidShell.path(MagicDeskApplication.applicationContext()))
                        + " -c " + ShellCommandLine.quote(environment + command) + " 2>&1", this::append);
                synchronized (this) { exitCode = result.exitCode(); }
            } catch (Exception failure) {
                synchronized (this) { error = ShellAccess.usefulMessage(failure); }
            } finally {
                finish();
            }
        }

        void finish() {
            try { resources.close(); }
            catch (RuntimeException failure) { recordCleanupFailure(failure); }
            finally { synchronized (this) { done = true; revision++; notifyAll(); } }
        }

        private synchronized void recordCleanupFailure(RuntimeException failure) {
            if (error.isEmpty()) error = ShellAccess.usefulMessage(failure);
        }

        synchronized void append(byte[] buffer, int offset, int length) {
            if (length == 0) return;
            bytes += length;
            if (length >= tail.length) {
                System.arraycopy(buffer, offset + length - tail.length, tail, 0, tail.length);
                next = 0;
            } else {
                final int first = Math.min(length, tail.length - next);
                System.arraycopy(buffer, offset, tail, next, first);
                if (first < length) System.arraycopy(buffer, offset + first, tail, 0, length - first);
                next = (next + length) % tail.length;
            }
            revision++; notifyAll();
        }

        private String output() {
            if (bytes <= tail.length || next == 0)
                return new String(tail, 0, (int) Math.min(bytes, tail.length), StandardCharsets.UTF_8);
            byte[] ordered = new byte[tail.length];
            System.arraycopy(tail, next, ordered, 0, tail.length - next);
            System.arraycopy(tail, 0, ordered, tail.length - next, next);
            return new String(ordered, StandardCharsets.UTF_8);
        }

        void cancel() {
            synchronized (this) {
                if (done || cancellation) return;
                cancellation = true; revision++; notifyAll();
            }
            try { resources.close(); }
            catch (RuntimeException failure) { recordCleanupFailure(failure); throw failure; }
        }

        synchronized JSONObject observe(long after, int timeout) throws Exception {
            if (timeout < 0 || timeout > 30000 || after < -1) throw new IllegalArgumentException("Invalid observation bound");
            long end = System.nanoTime() + timeout * 1_000_000L;
            while (!done && revision <= after && timeout > 0) {
                long remaining = (end - System.nanoTime()) / 1_000_000;
                if (remaining <= 0) break;
                // EVENT_WAIT: command output, cancellation or exit; expiry returns the current state, never cancels work.
                EventDrivenWaits.await(this, EventDrivenWaits.Reason.GUEST_OPERATION, remaining);
            }
            return snapshot();
        }

        synchronized JSONObject snapshot() throws org.json.JSONException {
            String state = !done ? "running" : error.isEmpty() && exitCode != null && exitCode == 0 ? "completed"
                    : cancellation ? "cancelled" : "failed";
            return new JSONObject().put("operationId", id).put("state", state).put("revision", revision)
                    .put("backend", backend.wireName).put("executorUid", uid).put("cancelRequested", cancellation)
                    .put("exitCode", exitCode == null ? JSONObject.NULL : exitCode)
                    .put("output", output()).put("outputBytes", bytes)
                    .put("truncated", bytes > tail.length).put("error", error).put("safeToRetry", false);
        }
    }
}
