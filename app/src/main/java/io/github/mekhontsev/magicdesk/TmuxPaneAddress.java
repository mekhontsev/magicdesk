package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** tmux owns the server, session and pane. Names and the currently selected window can change. */
record TmuxPaneAddress(String identity) {
    static final String FORMAT = "#{pid}.#{start_time}.#{session_id}.#{session_created}.#{pane_id}.#{pane_pid}.#{pane_dead}";

    TmuxPaneAddress {
        if (!identity.matches("[1-9][0-9]*\\.[0-9]+\\.\\$[0-9]+\\.[0-9]+\\.%[0-9]+\\.[1-9][0-9]*\\.0"))
            throw new IllegalArgumentException("No live tmux pane");
    }

    String session() { return identity.split("\\.")[2]; }
    String pane() { return identity.split("\\.")[4]; }

    static String query(CommandExecution owner, GuestEnvironmentCatalog.Account guest, ConsoleTerminalSession terminal,
            String format, OperationResources resources) throws IOException {
        String client = guest == null ? Long.toString(terminal.processId()) : terminal.outputEndpoint().tty();
        String field = guest == null ? "client_pid" : "client_tty";
        String script = "pane=$(tmux list-clients -F '#{" + field + "} #{pane_id}' | "
                + "while read -r client pane; do [ \"$client\" != " + ShellCommandLine.quote(client)
                + " ] || { printf '%s' \"$pane\"; break; }; done); "
                + "[ -n \"$pane\" ] && tmux display-message -p -t \"$pane\" " + ShellCommandLine.quote(format);
        if (guest != null) script = guest.exec("--network", "none", "--",
                "/bin/sh", "-c", "exec </dev/null\n" + script);
        try (var slot = resources.reserve(); var shell = owner.session("", false)) {
            slot.attach(shell::close);
            var result = shell.execute(script, null);
            String value = result.output();
            if (result.exitCode() != 0 || !terminal.isReady()) throw new IOException("Cannot determine tmux pane");
            return value.endsWith("\n") ? value.substring(0, value.length() - 1) : value;
        }
    }

    String attach() {
        // Check before attaching, not only before sending: even an idle client affects session_attached.
        return "exec tmux -u -C " + guard(false)
                + ShellCommandLine.quote("attach-session -E -f ignore-size -t '" + session() + "'");
    }

    // Test and dispatch inside the same server queue. A respawn can reuse the pane ID.
    private String guard(boolean typing) {
        // Even targeted send-keys fans out to other panes when synchronization is enabled.
        String format = FORMAT + ".#{synchronize-panes}" + (typing ? ".#{pane_in_mode}" : "");
        String expected = identity + (typing ? ".0.0" : ".0");
        return "if-shell -Ft '" + session() + ":." + pane() + "' '#{==:" + format + "," + expected + "}' ";
    }

    private String guarded(String command, boolean typing) {
        return guard(typing) + "'" + command + "' 'detach-client'";
    }

    String capture() {
        return guarded("capture-pane -Jpt " + pane(), false);
    }

    String key(ReplySequence.Input input) {
        if (input instanceof ReplySequence.Key key)
            return guarded("send-keys -t " + pane() + " " + key.tmux, true);
        byte[] bytes = ((ReplySequence.Text) input).value().getBytes(StandardCharsets.UTF_8);
        var command = new StringBuilder(32 + 3 * bytes.length).append("send-keys -t ").append(pane()).append(" -H");
        for (byte b : bytes)
            command.append(' ').append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
        return guarded(command.toString(), true);
    }
}
