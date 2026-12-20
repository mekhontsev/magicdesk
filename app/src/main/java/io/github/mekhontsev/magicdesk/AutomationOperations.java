package io.github.mekhontsev.magicdesk;

import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/** Per-runtime command receipts. Only completed attempts compete for history space. */
final class AutomationOperations implements AutoCloseable {
    private static final int LIMIT = 64;
    private static final int MAX_CHARS = 16384;
    private final LinkedHashMap<String, Attempt> active = new LinkedHashMap<>();
    private final LinkedHashMap<String, Attempt> completed = new LinkedHashMap<>();
    private boolean closed;

    final class Attempt implements CommandExecution.Completion {
        final String id;
        private final String operation, sessionId;
        private final long started = System.nanoTime();
        private final CountDownLatch finished = new CountDownLatch(1);
        private volatile Outcome outcome;

        private Attempt(String id, String operation, String sessionId) {
            this.id = id;
            this.operation = operation;
            this.sessionId = sessionId;
        }

        @Override public void complete(int code, String output, Throwable error) {
            complete(code, output, error, null);
        }

        void complete(int code, String output, Throwable error, String directory) {
            synchronized (AutomationOperations.this) {
                if (!active.remove(id, this)) return;
                String message = error == null ? "" : error.getMessage();
                outcome = new Outcome(error instanceof CancellationException ? "cancelled"
                        : error != null || code != 0 ? "failed" : "succeeded", code,
                        bounded(output), output != null && output.length() > MAX_CHARS,
                        bounded(message), elapsed(), directory);
                if (!closed) {
                    completed.put(id, this);
                    if (completed.size() > LIMIT) completed.remove(completed.keySet().iterator().next());
                }
            }
            finished.countDown();
        }

        private long elapsed() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started); }

        JSONObject status(int timeout) throws JSONException {
            if (timeout > 0) try {
                // EVENT_WAIT: expiry reports a still-running command; it never terminates it.
                finished.await(timeout, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Operation wait interrupted", interrupted);
            }
            var result = outcome;
            var data = new JSONObject().put("operationId", id).put("operation", operation)
                    .put("sessionId", sessionId).put("completed", result != null)
                    .put("state", result == null ? "running" : result.state())
                    .put("elapsedMillis", result == null ? elapsed() : result.elapsedMillis());
            if (result != null) {
                if (result.code() >= 0) data.put("exitCode", result.code());
                if (result.directory() != null) data.put("workingDirectory", result.directory());
                data.put("output", result.output()).put("outputTruncated", result.truncated());
                if (!result.error().isEmpty()) data.put("error", result.error());
            }
            return data;
        }
    }

    private record Outcome(String state, int code, String output, boolean truncated, String error,
                           long elapsedMillis, String directory) { }

    private static String bounded(String text) {
        if (text == null) return "";
        if (text.length() <= MAX_CHARS) return text;
        int start = text.length() - MAX_CHARS;
        return text.substring(Character.isLowSurrogate(text.charAt(start)) ? start + 1 : start);
    }

    Attempt begin(String operation, String sessionId) {
        return begin(operation, sessionId, UUID.randomUUID().toString());
    }

    synchronized Attempt begin(String operation, String sessionId, String id) {
        if (!id.matches("[a-zA-Z0-9_-]{16,64}"))
            throw new IllegalArgumentException("operationId must have 16-64 letters, digits, underscores or hyphens");
        if (active.containsKey(id) || completed.containsKey(id))
            throw new IllegalArgumentException("operationId already used; check get_operation instead");
        if (closed || active.size() >= LIMIT) throw new IllegalStateException("Operation tracker unavailable or full");
        var attempt = new Attempt(id, operation, sessionId);
        active.put(attempt.id, attempt);
        return attempt;
    }

    synchronized Attempt require(String id) {
        var attempt = active.get(id);
        if (attempt == null) attempt = completed.get(id);
        if (attempt == null) throw new IllegalArgumentException("Unknown or expired operation ID");
        return attempt;
    }

    @Override public synchronized void close() {
        closed = true;
        for (var attempt : java.util.List.copyOf(active.values()))
            attempt.complete(-1, "", new CancellationException("Tracking stopped"));
        completed.clear();
    }
}
