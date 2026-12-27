package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.List;

/** The guest helper owns session setup/cleanup; Exec carries only its arguments. */
final class LinuxGraphicalEnvironment {
    static List<String> arguments(String helper, GraphicalProtocol protocol, boolean routed,
            String settingsHelper, String command) {
        var arguments = new ArrayList<>(List.of(helper, "--session", protocol == GraphicalProtocol.X11 && routed
                ? "x11-routed" : protocol.wireName, "--files", "--"));
        if (settingsHelper != null) arguments.addAll(List.of(settingsHelper, "--"));
        // The session helper already ran the login profile before setting up PATH and D-Bus.
        arguments.addAll(List.of("/bin/sh", "-c", command));
        return List.copyOf(arguments);
    }

    private LinuxGraphicalEnvironment() { }
}
