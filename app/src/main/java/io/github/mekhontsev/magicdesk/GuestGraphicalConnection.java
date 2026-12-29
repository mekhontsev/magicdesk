package io.github.mekhontsev.magicdesk;

/** Explicit guest addresses and per-launch authentication; no host filesystem aliases. */
final class GuestGraphicalConnection {
    static final String WAYLAND_PATH = LinuxConnectionContract.WAYLAND_PATH;
    // Login, init and services with a private /tmp must resolve the same APK helpers.
    static final String HELPERS = "/etc/magicdesk-helpers";

    static String mountHelpers(String sourceWord) {
        return " --bind-ro-create " + sourceWord + " " + HELPERS;
    }

    static final String APK_HELPERS = mountHelpers("\"${MAGICDESK_GUEST_LIBRARIES:?Missing helpers}\"");

    static final String SETTINGS_HELPER = HELPERS + "/libmagicdesk_linux_settings.so";

    static GuestLaunchPlan plan(GuestEnvironment environment, String directory, String command,
            GraphicalProtocol protocol) {
        return plan(environment, directory, command, protocol, false);
    }

    /**
     * An application session runs its command through the appearance helper inside the guest's
     * session bus. Without forwarded preferences the helper only executes the command.
     */
    static GuestLaunchPlan plan(GuestEnvironment environment, String directory, String command,
            GraphicalProtocol protocol, boolean appearance) {
        return new GuestLaunchPlan(environment, directory, LinuxGraphicalEnvironment.arguments(
                HELPERS + "/libmagicdesk_guest_files.so", protocol, true, appearance ? SETTINGS_HELPER : null, command));
    }

    static String invocation(GuestLaunchPlan plan, GraphicalProtocol protocol) {
        return "set -eu; " + plan.invocation(GuestLaunchPlan.Cli.MAGICDESK, routes(protocol), false);
    }

    private static String routes(GraphicalProtocol protocol) {
        String endpoint = "\"${MAGICDESK_GRAPHICS_ENDPOINT:?Missing graphical endpoint}\"";
        String source = protocol == GraphicalProtocol.WAYLAND ? ShellCommandLine.quote(WAYLAND_PATH)
                : "\"/tmp/.X11-unix/X${DISPLAY#:}\"";
        return (protocol == GraphicalProtocol.X11 ? " --socket-resource-path " : " --socket-path ") + source + " " + endpoint
                + (protocol == GraphicalProtocol.X11 ? " --socket-resource-abstract " + source + " " + endpoint : "");
    }

    static String managedInvocation(GuestLaunchPlan plan, GraphicalProtocol protocol, boolean desktop, boolean boot) {
        // A desktop's foreground command owns its services. An application launcher
        // may exit immediately after handing a window to another process.
        String options = (desktop ? " --exit-with-command" : "")
                + APK_HELPERS
                + " --env \"MAGICDESK_AUTOMATION_SOCKET=${MAGICDESK_AUTOMATION_SOCKET:-}\""
                + " --env \"MAGICDESK_AUTOMATION_TOKEN=${MAGICDESK_AUTOMATION_TOKEN:-}\""
                + " --env MAGICDESK_AUTOMATION_HELPER=" + SETTINGS_HELPER
                + AndroidWindowEnvironment.guestArguments(HELPERS, protocol)
                + " --env \"MAGICDESK_APPEARANCE_SOCKET=${MAGICDESK_APPEARANCE_SOCKET:-}\""
                + " --env \"MAGICDESK_APPEARANCE_TOKEN=${MAGICDESK_APPEARANCE_TOKEN:-}\""
                + " --env \"MAGICDESK_GUEST_FILES_SOCKET=$MAGICDESK_GUEST_FILES_SOCKET\""
                + " --env \"MAGICDESK_GUEST_FILES_TOKEN=$MAGICDESK_GUEST_FILES_TOKEN\""
                + routes(protocol);
        return "set -eu; export MAGICDESK_MOUNTED_HELPERS=1; "
                + plan.invocation(GuestLaunchPlan.Cli.MAGICDESK, options, boot);
    }
    private GuestGraphicalConnection() { }
}
