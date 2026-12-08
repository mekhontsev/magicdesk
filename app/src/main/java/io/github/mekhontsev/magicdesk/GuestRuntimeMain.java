package io.github.mekhontsev.magicdesk;

import java.nio.file.Path;

/** Short-lived shell-side preparation. The calling shell retains all guest descriptors. */
public final class GuestRuntimeMain {
    static Path bundle(int uid, Path source, Path staging) throws Exception {
        // App UIDs execute the immutable APK helpers, never copies in writable data.
        return uid == 0 || uid == 2000 ? GuestRuntimeArtifacts.prepare(source, staging)
                : GuestRuntimeArtifacts.packaged(source);
    }

    public static void main(String[] arguments) {
        try {
            int uid = android.system.Os.getuid();
            GuestLaunchPlan.requireIdentity(uid);
            if (arguments.length != 4)
                throw new IllegalArgumentException("Expected bundle, runtime directory, library and command");
            Path runtime = bundle(uid, Path.of(arguments[0]), Path.of(arguments[1]));
            switch (arguments[3]) {
                case "list", "init", "resolve", "path",
                        "install", "restore", "backup", "prune", "remove", "resolver", "run", "exec", "login" ->
                    GuestLibraryLocation.prepare(Path.of(arguments[2]),
                            new RuntimeDataPaths(Path.of(System.getenv("HOME"))), uid, new GuestImageTool(runtime));
            }
            System.out.println("md_guest=" + ShellCommandLine.quote(runtime.toString()));
            switch (arguments[3]) {
                case "run", "exec", "login", "--store" -> {
                    if (System.getenv(VenusEnvironment.ENDPOINT) != null)
                        System.out.println("md_venus=" + ShellCommandLine.quote(
                                VenusEnvironment.prepare(Path.of(arguments[1])).toString()));
                    Path commands = uid == 0 || uid == 2000 ? runtime.resolve("commands")
                            : GuestRuntimeArtifacts.commands(Path.of(arguments[0]), Path.of(arguments[1]));
                    System.out.println("md_commands=" + ShellCommandLine.quote(commands.toString()));
                }
            }
        } catch (Exception error) {
            System.err.println("Shroot preparation failed: " + error.getMessage());
            System.exit(1);
        }
    }
    private GuestRuntimeMain() { }
}
