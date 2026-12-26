package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;

/** Only managed tmux clients have a durable destination. Never persist a shell command. */
record TmuxReplyTarget(DesktopExecBackend backend, String scope, int uid,
        GuestEnvironmentCatalog.Account guest, TmuxPaneAddress address) {
    static TmuxReplyTarget resolve(ConsoleTerminalSession terminal, OperationResources resources) throws IOException {
        var transport = terminal.actionTransport();
        if (!transport.managedTmux && terminal.guestTmuxName == null) return null;
        var owner = transport.execution;
        var guest = terminal.initialEnvironment;
        String identity = TmuxPaneAddress.query(owner, guest, terminal, TmuxPaneAddress.FORMAT, resources);
        return new TmuxReplyTarget(owner.backend, owner.scope, owner.uid, guest, new TmuxPaneAddress(identity));
    }

    String command(CommandExecution owner) {
        if (backend != owner.backend || uid != owner.uid || !scope.equals(owner.scope))
            throw new IllegalStateException("Terminal identity changed");
        String attach = address.attach();
        return guest == null ? attach : "exec " + guest.exec("--network", "none", "--", "/bin/sh", "-c", attach);
    }

    JSONObject encode() throws JSONException {
        var result = new JSONObject().put("backend", backend.wireName).put("scope", scope)
                .put("uid", uid).put("pane", address.identity());
        if (guest != null) {
            var entry = guest.entry();
            result.put("guest", new JSONObject().put("id", entry.id()).put("name", entry.name())
                    .put("source", entry.source()).put("store", entry.store()).put("user", guest.user()));
        }
        return result;
    }

    static TmuxReplyTarget decode(JSONObject json) throws JSONException, IOException {
        var backend = DesktopExecBackend.parse(json.getString("backend"));
        var guest = json.optJSONObject("guest");
        if (guest == null && backend != DesktopExecBackend.TERMUX) throw new IOException("Missing guest");
        return new TmuxReplyTarget(backend, json.getString("scope"), json.getInt("uid"),
                guest == null ? null : new GuestEnvironmentCatalog.Account(
                        GuestEnvironmentCatalog.parseEntry(guest, backend), guest.getString("user")),
                new TmuxPaneAddress(json.getString("pane")));
    }
}
