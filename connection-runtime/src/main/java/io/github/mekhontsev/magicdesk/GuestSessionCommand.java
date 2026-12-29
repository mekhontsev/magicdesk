package io.github.mekhontsev.magicdesk;

import java.util.List;

/** Boot init as guest root, but run the session as the account selected by the original invocation. */
public final class GuestSessionCommand {
    private GuestSessionCommand() { }

    public static String boot(String launcher, String store, String user, String bindings,
            String directory, List<String> command) {
        String exec = launcher + " exec " + ShellCommandLine.quote(store);
        // The account lookup must not publish ports, claim session endpoints or need the program's cwd.
        String asUser = exec + (user.isEmpty() ? "" : " --user " + ShellCommandLine.quote(user))
                + " --network none --cwd /";
        String asRoot = exec + " --user 0:0 --cwd /" + bindings;
        String path = "export PATH=\"$PATH:/nix/var/nix/profiles/system/sw/bin\"; ";
        String probe = path + "u=$(id -u) && g=$(id -g) && printf '%s:%s' \"$u\" \"$g\"";
        String check = path + "if command -v shrootkit-init >/dev/null; then exec shrootkit-init --session \"$@\"; fi; "
                + "if command -v magicdesk-init >/dev/null && magicdesk-init --help | grep -q -- --session; "
                + "then exec magicdesk-init --session \"$@\"; fi; "
                + "echo 'Run sh ~/shrootkit --name NAME --resume in the host console to install shrootkit-init.' >&2; exit 1";
        return "md_ids=$(unset MAGICDESK_VENUS_ENDPOINT; " + asUser
                + " -- /bin/sh -c " + ShellCommandLine.quote(probe) + ") || exit $?; "
                + "exec " + asRoot + " -- /bin/sh -c " + ShellCommandLine.quote(check) + " sh \"$md_ids\" "
                + ShellCommandLine.quote(directory) + " " + ShellCommandLine.words(command);
    }
}
