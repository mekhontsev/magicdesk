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
        if (boot && grant.x11())
            env += "export XAUTHORITY=" + LinuxConnectionContract.XAUTHORITY + "; ";
        if (boot && grant.internet())
            env += "export MAGICDESK_WEB_ENDPOINT=" + LinuxConnectionContract.WEB_ENDPOINT + "; ";
        if (!grant.scoped() && env.isEmpty()) return List.of();
        String helper = grant.scoped() ? LinuxConnectionContract.SESSION_HELPER + " --connected-login " : "";
        return List.of("/bin/sh", "-c", env + "exec " + helper + "\"$SHELL\" -l");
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
