package io.github.mekhontsev.magicdesk.guestapp;

import android.content.Context;

/** Persistent launch intent. Neither live connections nor service permissions belong here. */
record CapsuleLaunch(Mode mode, String protocol, String command) {
    enum Mode { TERMINAL, DESKTOP, APPLICATION }
    static final CapsuleLaunch TERMINAL = new CapsuleLaunch(Mode.TERMINAL, "", "");

    CapsuleLaunch {
        command = command.strip();
        if (mode == Mode.TERMINAL) {
            protocol = "";
            command = "";
        } else if (!("x11".equals(protocol) || "wayland".equals(protocol))
                || command.isEmpty() || command.length() > 4096 || command.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid graphical command");
        }
    }

    boolean graphical() { return mode != Mode.TERMINAL; }

    static CapsuleLaunch read(Context context) {
        var saved = context.getSharedPreferences("launch", Context.MODE_PRIVATE);
        try {
            return new CapsuleLaunch(Mode.valueOf(saved.getString("mode", "TERMINAL")),
                    saved.getString("protocol", ""), saved.getString("command", ""));
        } catch (IllegalArgumentException invalid) { return TERMINAL; }
    }

    void save(Context context) {
        context.getSharedPreferences("launch", Context.MODE_PRIVATE).edit()
                .putString("mode", mode.name()).putString("protocol", protocol).putString("command", command).apply();
    }
}
