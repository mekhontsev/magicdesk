package io.github.mekhontsev.magicdesk.guestapp;

import java.util.List;
import io.github.mekhontsev.magicdesk.GuestSessionOptions;
import io.github.mekhontsev.magicdesk.GuestSessionSettings;
import io.github.mekhontsev.magicdesk.GuestSessionCommand;
import io.github.mekhontsev.magicdesk.LinuxConnectionContract;
import io.github.mekhontsev.magicdesk.ShellCommandLine;
import io.github.mekhontsev.magicdesk.documents.FolderMounts;

final class EnvironmentCommand {
    static java.nio.file.Path store(java.io.File home) { return home.toPath().resolve("linux"); }

    static GuestSessionSettings settings(android.content.Context context) {
        return new GuestSessionSettings(context, FolderMounts.INDEPENDENT);
    }

    static List<String> login(HostConnection.Grant grant, boolean boot) {
        // Init forwards session variables selectively. Restore only paths granted to this terminal.
        String env = "";
        if (boot && "x11".equals(grant.graphicsProtocol()))
            env += "export XAUTHORITY=" + LinuxConnectionContract.XAUTHORITY + "; ";
        if (boot && grant.internet())
            env += "export MAGICDESK_WEB_ENDPOINT=" + LinuxConnectionContract.WEB_ENDPOINT + "; ";
        if (!grant.scoped() && env.isEmpty()) return List.of();
        String helper = grant.automation() || grant.internet() ? LinuxConnectionContract.SESSION_HELPER + " --connected-login " : "";
        if (!grant.windows()) return List.of("/bin/sh", "-c", env + "exec " + helper + "\"$SHELL\" -l");

        // Read the credential after init has selected the account. Do not serialize it into an init command.
        String protocol = grant.graphicsProtocol();
        String client = LinuxConnectionContract.HELPERS + "/" + LinuxConnectionContract.windowHelper(protocol);
        env += "IFS= read -r MAGICDESK_WINDOW_TOKEN < " + LinuxConnectionContract.CREDENTIALS + "/"
                + LinuxConnectionContract.WINDOW_TOKEN_FILE + " || exit 1; "
                + "export MAGICDESK_WINDOW_TOKEN MAGICDESK_WINDOW_SOCKET=" + LinuxConnectionContract.WINDOW_SOCKET
                + " MAGICDESK_ANDROID=" + client + "; ";
        return List.of("/bin/sh", "-c", env + "exec " + LinuxConnectionContract.HELPERS
                + "/libmagicdesk_guest_files.so --session " + protocol + " -- --login " + helper + "\"$SHELL\"");
    }

    static String terminal(String runtime, String store, List<String> connections,
            GuestSessionOptions options, List<String> command) {
        // mksh is the PTY child. Its parent is the relay, not the Android service.
        String cli = ShellCommandLine.quote(runtime) + " --parent-pid \"$PPID\"";
        String bindings = connections.isEmpty() ? "" : " " + ShellCommandLine.words(connections);
        if (options.boot()) return GuestSessionCommand.boot(cli, store, options.user(), bindings, "", command);
        String account = options.user().isEmpty() ? "" : " --user " + ShellCommandLine.quote(options.user());
        return "exec " + cli + " login " + ShellCommandLine.quote(store) + account + bindings
                + (command.isEmpty() ? "" : " -- " + ShellCommandLine.words(command));
    }
    private EnvironmentCommand() { }
}
