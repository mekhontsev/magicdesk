package io.github.mekhontsev.magicdesk;

/** The executor selects the binary. Only the guest-visible path crosses the mount boundary. */
final class AndroidWindowEnvironment {
    static String helper(GraphicalProtocol protocol) {
        return LinuxConnectionContract.windowHelper(protocol.wireName);
    }

    static String guestArguments(String helpers, GraphicalProtocol protocol) {
        return guestArguments(helpers + "/" + helper(protocol));
    }

    static String prootArguments() {
        return "if [ -n \"${MAGICDESK_ANDROID:-}\" ]; then "
                + "set -- --bind \"$MAGICDESK_ANDROID:/tmp/magicdesk-android\""
                + guestArguments("/tmp/magicdesk-android") + " \"$@\"; fi; ";
    }

    private static String guestArguments(String helper) {
        return " --env \"MAGICDESK_WINDOW_SOCKET=${MAGICDESK_WINDOW_SOCKET:-}\""
                + " --env \"MAGICDESK_WINDOW_TOKEN=${MAGICDESK_WINDOW_TOKEN:-}\""
                + " --env \"MAGICDESK_WINDOW_CATALOG=${MAGICDESK_WINDOW_CATALOG:-}\""
                + " --env \"MAGICDESK_ANDROID=${MAGICDESK_WINDOW_SOCKET:+" + helper + "}\"";
    }

    // Native desktops share a server directory. Subsequent clients reuse
    // the entry instead of recreating it or touching the user's home.
    static String nativeMenu(String directory) {
        return "md_runtime=" + ShellCommandLine.quote(directory) + "\n" + """
                if [ -n "${MAGICDESK_ANDROID:-}" ] &&
                    { [ -f "$md_runtime/android/applications/magicdesk-android.desktop" ] ||
                      "$MAGICDESK_ANDROID" --menu "$md_runtime"; }; then
                    export PATH="$md_runtime/android/bin:$PATH"
                    export MAGICDESK_ANDROID_MENU="$md_runtime/android"
                    export XDG_CONFIG_DIRS="$md_runtime/android:${XDG_CONFIG_DIRS:-${PREFIX:-/usr}/etc/xdg}"
                    export XDG_DATA_DIRS="$md_runtime/android:${XDG_DATA_DIRS:-${PREFIX:-/usr}/share}"
                fi
                unset md_runtime
                """;
    }

    private AndroidWindowEnvironment() { }
}
