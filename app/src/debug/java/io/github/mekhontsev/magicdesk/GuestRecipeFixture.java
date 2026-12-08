package io.github.mekhontsev.magicdesk;

/** Runs prepared test stores through the production graphical shortcut path. */
public final class GuestRecipeFixture {
    static DesktopApplicationShortcut shortcut(String name, String store, String keyboard, String command, GraphicalProtocol protocol) {
        var plan = GuestGraphicalConnection.plan(new GuestEnvironment(store, "/tmp", ""), "/", command, protocol);
        return LinuxLaunchRecipe.graphicalGuest(name, plan, DesktopExecBackend.SHELL, keyboard, false, protocol, GuestSessionOptions.DIRECT);
    }

    public static void main(String[] args) {
        if (args.length != 6)
            throw new IllegalArgumentException("Expected protocol, store, XKB directory, name, guest command and receipt prefix");
        var shortcut = shortcut(args[3], args[1], args[2], args[4], GraphicalProtocol.parse(args[0]));
        String command = DesktopExecTemplate.expandArguments(shortcut.exec, DesktopLaunchArguments.empty(),
                shortcut.name, shortcut.icon, "");
        String prefix = args[5];
        String observed = "printf '0\\n' > " + ShellCommandLine.quote(prefix + ".started") + "; "
                + command + "; result=$?; printf '%s\\n' \"$result\" > "
                + ShellCommandLine.quote(prefix + ".exit") + "; exit \"$result\"";
        String exec = DesktopExecTemplate.encodeArguments(java.util.List.of("sh", "-c",
                "{ " + observed + "; } > " + ShellCommandLine.quote(prefix + ".log") + " 2>&1"));
        var observedShortcut = new DesktopApplicationShortcut(shortcut.name, shortcut.icon, exec, null, "",
                shortcut.launchMode, false, shortcut.execBackend, false).withGraphics(shortcut.graphics);
        System.out.print(DesktopEntryFile.encodeApplication(observedShortcut));
    }

    private GuestRecipeFixture() { }
}
