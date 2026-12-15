package io.github.mekhontsev.magicdesk;

import android.content.Context;

/** Retain the guest request separately from its rendered Exec. Never parse shell text to change users. */
record GuestShortcut(String store, String command, String directory, String user, boolean magicDesk,
        GuestSessionOptions rendered) {
    GuestShortcut {
        store = GuestEnvironment.absolute(store, "environment store");
        command = DesktopExecCommand.normalize(command);
        directory = DesktopExecWorkingDirectory.normalize(directory);
        user = GuestSessionOptions.account(user);
    }

    GuestSessionPreferences preferences(Context context, DesktopExecBackend backend, String path) {
        return new GuestSessionPreferences(context, backend, store, path, user);
    }

    // If an external editor replaces Exec, the old recipe no longer describes the shortcut.
    String binding(String exec) {
        return ApplicationRecipeKey.digest(exec, store, command, directory, user, Boolean.toString(magicDesk));
    }

    DesktopApplicationShortcut apply(DesktopApplicationShortcut source, GuestSessionOptions options) {
        if (options.equals(rendered)) return source;
        var graphics = source.graphics;
        var environment = new LinuxLaunchRecipe.Environment(LinuxLaunchRecipe.Kind.MANAGED_GUEST, store,
                source.execBackend, graphics == null ? "" : graphics.keyboardDirectory(), magicDesk);
        var target = LinuxLaunchRecipe.guest(source.name, environment, command, directory, options.user(),
                source.terminal ? LinuxLaunchRecipe.Presentation.TERMINAL : graphics.desktop()
                        ? LinuxLaunchRecipe.Presentation.DESKTOP : LinuxLaunchRecipe.Presentation.APPLICATION,
                graphics == null ? GraphicalProtocol.X11 : graphics.protocol(), options.boot());
        return source.withGuest(new GuestShortcut(store, command, directory, user, magicDesk, options), target);
    }
}
