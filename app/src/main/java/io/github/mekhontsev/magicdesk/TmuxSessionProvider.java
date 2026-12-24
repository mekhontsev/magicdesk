package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Looper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Shared tmux wire format and commands; native Termux also retains server-owned files. */
final class TmuxSessionProvider {
    private static final long RESULT_TIMEOUT_MILLIS = 5_000L;
    private static final int MAX_SESSION_NAME_LENGTH = 64;
    private static final String AVAILABLE_MARKER =
            "__MAGICDESK_TMUX_AVAILABLE__";
    private static final String UNAVAILABLE_MARKER =
            "__MAGICDESK_TMUX_UNAVAILABLE__";
    private static final String COMPLETE_MARKER = "__MAGICDESK_TMUX_COMPLETE__";
    private static final Pattern SESSION_ID = Pattern.compile("\\$[0-9]+");
    private record FilesKey(String packageName, int uid, String id, long created) { }
    private static final java.util.Map<FilesKey, ConsoleSessionFiles> FILES = new java.util.HashMap<>();

    static synchronized ConsoleSessionFiles files(Context context, String id, long created) {
        var endpoint = TermuxIntegration.inspect(context);
        endpoint.requireAvailable();
        return FILES.computeIfAbsent(new FilesKey(endpoint.packageName, endpoint.uid, id, created),
                ignored -> new ConsoleSessionFiles(context, DesktopExecBackend.TERMUX));
    }

    private static void reconcileFiles(TermuxIntegration.Endpoint endpoint, Snapshot snapshot) {
        // Failed queries (including no server) must not destroy retained attachments.
        if (!snapshot.complete) return;
        var removed = new ArrayList<ConsoleSessionFiles>();
        synchronized (TmuxSessionProvider.class) {
            FILES.entrySet().removeIf(entry -> {
                var key = entry.getKey();
                if (!key.packageName.equals(endpoint.packageName) || key.uid != endpoint.uid) return false;
                var session = snapshot.find(key.id);
                if (session != null && session.createdSeconds == key.created) return false;
                removed.add(entry.getValue()); return true;
            });
        }
        for (var files : removed) files.close();
    }
    static final String SESSIONS_COMMAND =
            "if ! command -v tmux >/dev/null 2>&1; then\n"
            + "  printf '" + UNAVAILABLE_MARKER + "\\n'\n"
            + "  exit 0\n"
            + "fi\n"
            + "printf '" + AVAILABLE_MARKER + "\\n'\n"
            + "if rows=$(LC_ALL=C tmux -u list-sessions -F '"
            + "#{session_id}\t#{session_name}\t#{session_windows}"
            + "\t#{session_attached}\t#{session_created}' "
            + "2>&1); then printf '%s\\n' \"$rows\" '" + COMPLETE_MARKER + "'; else\n"
            + "  case $rows in 'no server running on '*|'error connecting to '*': No such file or directory'|"
            + "'error connecting to '*' (No such file or directory)'|'error connecting to '*' (Connection refused)') ;;\n"
            + "    *) printf '%s\\n' \"$rows\" >&2; exit 1;; esac\n"
            + "  exit 0\nfi\n";
    private static final String LIST_COMMAND = SESSIONS_COMMAND
            + "tmux -u list-clients -F 'CLIENT\t#{client_pid}\t#{session_id}' 2>/dev/null || true\n"
            + "tmux -u list-panes -a -F 'PANE\t#{pane_pid}\t#{session_id}' 2>/dev/null || true";

    private TmuxSessionProvider() {
    }

    static void list(
            final Context context,
            final Callback callback) {
        if (context == null || callback == null) {
            throw new IllegalArgumentException(
                    "tmux context and callback are required");
        }
        final Context appContext = context.getApplicationContext();
        final TermuxIntegration.Endpoint endpoint = TermuxIntegration.inspect(appContext);
        if (!endpoint.installed) {
            callback.onResult(Snapshot.unavailable(
                    "Termux is not installed"), null);
            return;
        }
        if (!endpoint.available()) {
            callback.onResult(null, new IOException(
                    endpoint.packageName + ": " + endpoint.error));
            return;
        }
        try {
            TermuxIntegration.runBackgroundShellCommandForResult(
                    appContext,
                    endpoint,
                    LIST_COMMAND,
                    "MagicDesk tmux sessions",
                    endpoint.homeDirectory,
                    RESULT_TIMEOUT_MILLIS,
                    (result, error) -> {
                        if (error != null) {
                            callback.onResult(null, error);
                            return;
                        }
                        if (result == null || !result.success()) {
                            callback.onResult(null, new IOException(
                                    result == null
                                            ? "missing Termux command result"
                                            : result.usefulMessage()));
                            return;
                        }
                        final Snapshot snapshot;
                        try {
                            snapshot = parse(result.stdout);
                            reconcileFiles(endpoint, snapshot);
                        } catch (IllegalArgumentException parseError) {
                            callback.onResult(null, parseError);
                            return;
                        }
                        callback.onResult(snapshot, null);
                    });
        } catch (RuntimeException error) {
            callback.onResult(null, error);
        }
    }

    static Snapshot listBlocking(final Context context) throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IOException("tmux session query cannot block the UI");
        }
        final CountDownLatch complete = new CountDownLatch(1);
        final Snapshot[] snapshot = new Snapshot[1];
        final Throwable[] failure = new Throwable[1];
        list(context, (result, error) -> {
            snapshot[0] = result;
            failure[0] = error;
            complete.countDown();
        });
        try {
            // EVENT_WAIT: Termux delivers the listing or the caller receives a query timeout.
            if (!complete.await(
                    RESULT_TIMEOUT_MILLIS + 1_000L,
                    TimeUnit.MILLISECONDS)) {
                throw new IOException("tmux session query timed out");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("tmux session query was interrupted", error);
        }
        if (failure[0] != null) {
            throw new IOException(
                    ShellAccess.usefulMessage(failure[0]), failure[0]);
        }
        if (snapshot[0] == null) {
            throw new IOException("tmux session query returned no result");
        }
        return snapshot[0];
    }

    static Snapshot parse(final String output) {
        final String normalized = output == null
                ? "" : output.replace("\r", "");
        final String[] lines = normalized.split("\n", -1);
        if (lines.length == 0 || UNAVAILABLE_MARKER.equals(lines[0])) {
            return Snapshot.unavailable("tmux is not installed");
        }
        if (!AVAILABLE_MARKER.equals(lines[0])) {
            throw new IllegalArgumentException(
                    "invalid tmux session response");
        }
        final List<Session> sessions = new ArrayList<>();
        final java.util.Map<Long, String> clients = new java.util.LinkedHashMap<>();
        final java.util.Map<String, String> terminals = new java.util.LinkedHashMap<>();
        final java.util.Map<String, java.util.Set<Integer>> panes = new java.util.LinkedHashMap<>();
        boolean complete = false;
        for (int index = 1; index < lines.length; index++) {
            if (lines[index].isEmpty()) {
                continue;
            }
            if (COMPLETE_MARKER.equals(lines[index])) { complete = true; continue; }
            final String[] fields = lines[index].split("\t", -1);
            if (fields.length == 3 && "TTY".equals(fields[0])) {
                if (!isSessionId(fields[2])) throw new IllegalArgumentException("invalid tmux terminal");
                if (!fields[1].isEmpty()) terminals.put(fields[1], fields[2]);
                continue;
            }
            if (fields.length == 3 && "PANE".equals(fields[0])) {
                if (!isSessionId(fields[2])) throw new IllegalArgumentException("invalid tmux pane");
                // remain-on-exit retains the pane and its session, but not a process.
                if (fields[1].isEmpty()) continue;
                final int pid = Integer.parseInt(fields[1]);
                if (pid <= 0) throw new IllegalArgumentException("invalid tmux pane");
                panes.computeIfAbsent(fields[2], ignored -> new java.util.HashSet<>()).add(pid);
                continue;
            }
            if (fields.length == 3 && "CLIENT".equals(fields[0])) {
                final long pid = Long.parseLong(fields[1]);
                if (pid <= 0 || !isSessionId(fields[2])) throw new IllegalArgumentException("invalid tmux client");
                clients.put(pid, fields[2]);
                continue;
            }
            if (fields.length != 5 || !isSessionId(fields[0])) {
                throw new IllegalArgumentException(
                        "invalid tmux session record");
            }
            try {
                final int windows = Integer.parseInt(fields[2]);
                final int attachedClients = Integer.parseInt(fields[3]);
                final long createdSeconds = Long.parseLong(fields[4]);
                if (windows < 0 || attachedClients < 0
                        || createdSeconds < 0L) {
                    throw new NumberFormatException("negative tmux metadata");
                }
                sessions.add(new Session(
                        fields[0],
                        fields[1],
                        windows,
                        attachedClients,
                        createdSeconds));
            } catch (NumberFormatException error) {
                throw new IllegalArgumentException(
                        "invalid tmux session metadata", error);
            }
        }
        return new Snapshot(true, complete, "", sessions, clients, panes, terminals);
    }

    static String attachCommand(final String sessionId) {
        if (!isSessionId(sessionId)) {
            throw new IllegalArgumentException("invalid tmux session id");
        }
        // xterm-256color does not advertise OSC 8; declare it for this client only.
        return "exec tmux -T hyperlinks attach-session -t "
                + ShellCommandLine.quote(sessionId);
    }

    static String createCommand(final String name) {
        final String normalized = normalizeName(name);
        return "tmux new-session -d -s "
                + ShellCommandLine.quote(normalized);
    }

    record Selection(Session session, Snapshot snapshot) {}
    interface SessionCallback { void onResult(Selection selection, Throwable error); }

    static void resolve(Context context, Session selected, SessionCallback callback) {
        list(context, (snapshot, error) -> {
            if (error != null) { callback.onResult(null, error); return; }
            final Session live = snapshot.findSame(selected);
            if (live == null) {
                callback.onResult(null, new IOException(snapshot.available ? "tmux session no longer exists" : snapshot.detail));
            } else callback.onResult(new Selection(live, snapshot), null);
        });
    }

    static void prepare(Context context, String id, String name, SessionCallback callback) {
        if ((id == null) == (name == null)) throw new IllegalArgumentException("choose a tmux id or name");
        if (id != null && !isSessionId(id)) throw new IllegalArgumentException("invalid tmux session id");
        final String normalized = name == null ? null : normalizeName(name);
        list(context, (snapshot, error) -> {
            if (error != null || !snapshot.available) {
                callback.onResult(null, error == null ? new IOException(snapshot.detail) : error);
                return;
            }
            final Session existing = id == null ? snapshot.findName(normalized) : snapshot.find(id);
            if (existing != null) { callback.onResult(new Selection(existing, snapshot), null); return; }
            if (id != null) { callback.onResult(null, new IOException("tmux session no longer exists")); return; }
            run(context, createCommand(normalized), failure -> {
                if (failure != null) { callback.onResult(null, failure); return; }
                list(context, (created, queryError) -> {
                    final Session session = created == null ? null : created.findName(normalized);
                    if (queryError != null || session == null) callback.onResult(null, queryError != null
                            ? queryError : new IOException("created tmux session was not found"));
                    else callback.onResult(new Selection(session, created), null);
                });
            });
        });
    }

    static Selection prepareBlocking(Context context, String id, String name) throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IOException("tmux preparation cannot block UI");
        final java.util.concurrent.CompletableFuture<Selection> result = new java.util.concurrent.CompletableFuture<>();
        prepare(context, id, name, (session, error) -> {
            if (error == null) result.complete(session); else result.completeExceptionally(error);
        });
        // EVENT_WAIT: bounded query/create/query completion; expiry fails this preparation.
        try { return result.get(3 * RESULT_TIMEOUT_MILLIS + 1_000L, TimeUnit.MILLISECONDS); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException("tmux preparation interrupted", error); }
        catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
            throw new IOException("tmux preparation failed", error);
        }
    }

    static void rename(Context context, Session session, String name, java.util.function.Consumer<Throwable> callback) {
        run(context, renameCommand(session, name), callback);
    }

    static String renameCommand(Session session, String name) {
        // "--" keeps a permitted leading '-' in the new name from being read as an option.
        return sessionCommand(session, "tmux rename-session -t " + ShellCommandLine.quote(session.id)
                + " -- " + ShellCommandLine.quote(normalizeName(name)));
    }

    static void end(Context context, Session session, java.util.function.Consumer<Throwable> callback) {
        final String command = sessionCommand(session, "tmux kill-session -t " + ShellCommandLine.quote(session.id));
        final String identity = "tmuxSessionId=" + session.id + " createdSeconds=" + session.createdSeconds;
        DesktopAutomationEventJournal.record("tmux", "end-requested", true, identity);
        run(context, command, failure -> {
            DesktopAutomationEventJournal.record("tmux", "end-result", failure == null,
                    identity + (failure == null ? "" : " error=" + ShellAccess.usefulMessage(failure)));
            if (failure == null) {
                var endpoint = TermuxIntegration.inspect(context);
                ConsoleSessionFiles files;
                synchronized (TmuxSessionProvider.class) {
                    files = FILES.remove(new FilesKey(endpoint.packageName, endpoint.uid, session.id, session.createdSeconds));
                }
                if (files != null) files.close();
            }
            callback.accept(failure);
        });
    }

    static String sessionCommand(Session session, String command) {
        if (!isSessionId(session.id) || session.createdSeconds < 0) throw new IllegalArgumentException("invalid tmux identity");
        // A picker can outlive its server. Never rename/end a new session reusing that id.
        return "test \"$(tmux display-message -p -t " + ShellCommandLine.quote(session.id)
                + " '#{session_created}' 2>/dev/null)\" = " + ShellCommandLine.quote(Long.toString(session.createdSeconds))
                + " || { printf 'tmux session no longer exists\\n' >&2; exit 1; }\n" + command;
    }

    private static void run(Context context, String command, java.util.function.Consumer<Throwable> callback) {
        try {
            final var endpoint = TermuxIntegration.inspect(context);
            endpoint.requireAvailable();
            TermuxIntegration.runBackgroundShellCommandForResult(context, endpoint, command,
                    "MagicDesk tmux", endpoint.homeDirectory, RESULT_TIMEOUT_MILLIS, (result, error) ->
                            callback.accept(error != null ? error : result != null && result.success() ? null
                                    : new IOException(result == null ? "missing tmux result" : result.usefulMessage())));
        } catch (RuntimeException error) { callback.accept(error); }
    }

    static String normalizeName(final String value) {
        final String name = value == null ? "" : value.trim();
        if (name.isEmpty() || name.length() > MAX_SESSION_NAME_LENGTH) {
            throw new IllegalArgumentException(
                    "tmux session name must contain 1 to 64 characters");
        }
        for (int index = 0; index < name.length(); index++) {
            final char character = name.charAt(index);
            if (Character.isISOControl(character)
                    || character == ':' || character == '.') {
                throw new IllegalArgumentException(
                        "tmux session name cannot contain controls, ':' or '.'");
            }
        }
        return name;
    }

    static boolean isSessionId(final String value) {
        return value != null && SESSION_ID.matcher(value).matches();
    }

    interface Callback {
        void onResult(Snapshot snapshot, Throwable error);
    }

    static final class Snapshot {
        final boolean available;
        final boolean complete;
        final String detail;
        final List<Session> sessions;
        final java.util.Map<Long, String> clients;
        final java.util.Map<String, String> terminals;
        final java.util.Map<String, java.util.Set<Integer>> panes;

        private Snapshot(
                final boolean available,
                final boolean complete,
                final String detail,
                final List<Session> sessions, final java.util.Map<Long, String> clients,
                final java.util.Map<String, java.util.Set<Integer>> panes, java.util.Map<String, String> terminals) {
            this.available = available;
            this.complete = complete;
            this.detail = detail == null ? "" : detail;
            this.sessions = Collections.unmodifiableList(
                    new ArrayList<>(sessions));
            this.clients = java.util.Map.copyOf(clients);
            this.terminals = java.util.Map.copyOf(terminals);
            final var copied = new java.util.LinkedHashMap<String, java.util.Set<Integer>>();
            panes.forEach((id, pids) -> copied.put(id, java.util.Set.copyOf(pids)));
            this.panes = java.util.Map.copyOf(copied);
        }

        static Snapshot unavailable(final String detail) {
            return new Snapshot(false, false, detail, Collections.emptyList(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of());
        }

        Session findName(String name) {
            for (Session session : sessions) if (session.name.equals(name)) return session;
            return null;
        }

        Session findSame(Session selected) {
            Session live = find(selected.id);
            return live != null && live.createdSeconds == selected.createdSeconds ? live : null;
        }

        Session find(final String sessionId) {
            for (final Session session : sessions) {
                if (session.id.equals(sessionId)) {
                    return session;
                }
            }
            return null;
        }
    }

    static final class Session {
        final String id;
        final String name;
        final int windows;
        final int attachedClients;
        final long createdSeconds;

        Session(
                final String id,
                final String name,
                final int windows,
                final int attachedClients,
                final long createdSeconds) {
            this.id = id;
            this.name = name;
            this.windows = windows;
            this.attachedClients = attachedClients;
            this.createdSeconds = createdSeconds;
        }

        boolean attached() {
            return attachedClients > 0;
        }
    }
}
