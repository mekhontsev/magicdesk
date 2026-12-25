package io.github.mekhontsev.magicdesk.guestapp;

import java.util.List;
import io.github.mekhontsev.magicdesk.GuestSessionOptions;
import io.github.mekhontsev.magicdesk.GuestSessionSettings;
import io.github.mekhontsev.magicdesk.GuestSessionCommand;
import io.github.mekhontsev.magicdesk.LinuxConnectionContract;
import io.github.mekhontsev.magicdesk.ShellCommandLine;
import io.github.mekhontsev.magicdesk.documents.FolderMounts;

final class EnvironmentCommand {
    static java.nio.file.Path store(java.io.File data) {
        return new io.github.mekhontsev.magicdesk.RuntimeDataPaths(data.toPath()).linux();
    }

    static GuestSessionSettings settings(android.content.Context context) {
        return new GuestSessionSettings(context, FolderMounts.INDEPENDENT);
    }

    static List<String> login(HostConnection.Grant grant, boolean boot) {
        return login(grant, boot, CapsuleLaunch.TERMINAL);
    }

    static List<String> login(HostConnection.Grant grant, boolean boot, CapsuleLaunch launch) {
        if (launch.graphical() && !launch.protocol().equals(grant.graphicsProtocol()))
            throw new IllegalArgumentException("Graphical launch requires its selected display");
        // Init forwards session variables selectively. Restore only paths granted to this terminal.
        String env = "";
        if (boot && "x11".equals(grant.graphicsProtocol()))
            env += "export XAUTHORITY=" + LinuxConnectionContract.XAUTHORITY + "; ";
        if (boot && grant.internet())
            env += "export MAGICDESK_WEB_ENDPOINT=" + LinuxConnectionContract.WEB_ENDPOINT + "; ";
        if (!launch.graphical() && !grant.scoped() && env.isEmpty()) return List.of();
        String helper = grant.automation() || grant.internet() ? LinuxConnectionContract.SESSION_HELPER + " --connected-login " : "";
        if (!grant.windows() && !launch.graphical())
            return List.of("/bin/sh", "-c", env + "exec " + helper + "\"$SHELL\" -l");

        // Read the credential after init has selected the account. Do not serialize it into an init command.
        String protocol = grant.graphicsProtocol();
        if (grant.windows()) {
            String client = LinuxConnectionContract.HELPERS + "/" + LinuxConnectionContract.windowHelper(protocol);
            env += "IFS= read -r MAGICDESK_WINDOW_TOKEN < " + LinuxConnectionContract.CREDENTIALS + "/"
                    + LinuxConnectionContract.WINDOW_TOKEN_FILE + " || exit 1; "
                    + "export MAGICDESK_WINDOW_TOKEN MAGICDESK_WINDOW_SOCKET=" + LinuxConnectionContract.WINDOW_SOCKET
                    + " MAGICDESK_ANDROID=" + client + "; ";
        }
        String session = env + "exec " + LinuxConnectionContract.HELPERS
                + "/libmagicdesk_guest_files.so --session " + protocol + " -- --login " + helper;
        if (!launch.graphical()) return List.of("/bin/sh", "-c", session + "\"$SHELL\"");
        // The text belongs to the guest shell, never to the Android PTY launcher or init.
        String run = grant.automation() ? "" :
                "if command -v dbus-run-session >/dev/null; then exec dbus-run-session -- /bin/sh -c \"$1\"; fi; ";
        return List.of("/bin/sh", "-c", session + "\"$@\"", "session",
                "/bin/sh", "-c", run + "exec /bin/sh -c \"$1\"", "launch", launch.command());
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
