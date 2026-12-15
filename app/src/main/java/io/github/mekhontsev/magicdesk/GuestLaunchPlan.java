package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Argument-only contract shared by terminal, background and graphical launch adapters. */
public record GuestLaunchPlan(GuestEnvironment environment, String directory, List<String> command, boolean magicDesk,
        GuestNetworkProfile network) {
    public static final String TOOL = "shroot";
    enum Cli {
        MAGICDESK, STANDALONE;

        String launcher() {
            return this == MAGICDESK ? "\"$MAGICDESK_ANDROID_SHELL\" \"$MAGICDESK_TOOLS/shroot\"" : TOOL;
        }

    }
    public GuestLaunchPlan(GuestEnvironment environment, String directory, List<String> command) {
        this(environment, directory, command, false);
    }
    public GuestLaunchPlan(GuestEnvironment environment, String directory, List<String> command, boolean magicDesk) {
        this(environment, directory, command, magicDesk, GuestNetworkProfile.HOST);
    }

    public GuestLaunchPlan {
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(network, "network");
        directory = environment.image() && (directory == null || directory.isEmpty()) ? ""
                : GuestEnvironment.absolute(directory, "guest directory");
        command = List.copyOf(command);
        if (command.isEmpty() && !environment.image() || command.size() > 900 || !command.isEmpty() && !command.get(0).startsWith("/"))
            throw new IllegalArgumentException("Guest command must name an absolute executable");
        int size = 0;
        for (String argument : command) {
            if (argument.indexOf('\0') >= 0 || (size += argument.length()) > 65536)
                throw new IllegalArgumentException("Invalid guest command arguments");
        }
    }

    public List<String> arguments() {
        return arguments(Cli.MAGICDESK);
    }

    List<String> arguments(Cli cli) {
        var result = new ArrayList<>(launcherArguments(cli));
        result.add("--");
        result.addAll(command);
        return List.copyOf(result);
    }

    List<String> launcherArguments() {
        return launcherArguments(Cli.MAGICDESK);
    }

    List<String> launcherArguments(Cli cli) {
        if (cli == Cli.STANDALONE && (!environment.image() || magicDesk))
            throw new IllegalArgumentException("The standalone Shroot CLI requires a store and no Android command bridge");
        var result = new ArrayList<>(environment.image()
                ? List.of(TOOL, command.isEmpty() ? "login" : "exec", environment.store())
                : List.of(TOOL, "--store", environment.store(), "--home", environment.home()));
        if (!directory.isEmpty()) result.addAll(List.of("--cwd", directory));
        if (environment.image() && !environment.home().isEmpty()) result.addAll(List.of("--env", "HOME=" + environment.home()));
        if (!environment.user().isEmpty()) result.addAll(List.of("--user", environment.user()));
        addSessionArguments(result);
        return List.copyOf(result);
    }

    private void addSessionArguments(List<String> result) {
        if (magicDesk) result.add("--magicdesk");
        result.addAll(network.arguments());
    }

    public static void requireIdentity(int uid) {
        if (uid != 2000 && uid != 0 && !(uid >= 10000 && uid % 100000 >= 10000 && uid % 100000 <= 19999))
            throw new IllegalStateException("Shroot is unavailable for the selected executor");
    }

    String invocation(Cli cli, String attachments, boolean boot) {
        if (!boot) return "exec " + prefix(cli) + attachments + " -- " + ShellCommandLine.words(command);
        if (!environment.image() || cli == Cli.STANDALONE && magicDesk)
            throw new IllegalArgumentException("Boot requires a managed Shroot store and a compatible launcher");
        var args = new ArrayList<String>();
        addSessionArguments(args);
        if (network.mode() == GuestNetworkProfile.Mode.HOST)
            args.addAll(List.of(cli == Cli.STANDALONE ? "--network" : "--magicdesk-fallback-network", "bridge"));
        return GuestSessionCommand.boot(cli.launcher(), environment.store(), environment.user(),
                " " + ShellCommandLine.words(args) + attachments, directory, command);
    }

    private String prefix(Cli cli) {
        var args = launcherArguments(cli);
        return cli.launcher() + " " + ShellCommandLine.words(args.subList(1, args.size()));
    }
}
