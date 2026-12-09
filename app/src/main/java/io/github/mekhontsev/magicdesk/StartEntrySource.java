package io.github.mekhontsev.magicdesk;

/** Classifies existing catalog entries without changing identity or launch policy. */
final class StartEntrySource {
    private StartEntrySource() { }

    static ShellComposition.Section of(StartMenuEntry entry, String ownPackage) {
        if (entry.builtIn != null || entry.action != null || entry.kind == StartMenuEntry.Kind.TERMINALS)
            return ShellComposition.Section.MAGICDESK;
        if (entry.app != null) return ownPackage.equals(entry.app.packageName)
                ? ShellComposition.Section.MAGICDESK : ShellComposition.Section.ANDROID;
        var app = entry.desktopApplication;
        if (app != null) {
            if (GuestSessionPreferences.guestPath(app.desktopFilePath)) return ShellComposition.Section.LINUX;
            if (app.shortcut.execBackend == DesktopExecBackend.TERMUX) return ShellComposition.Section.TERMUX;
        }
        return ShellComposition.Section.SHORTCUTS;
    }
}
