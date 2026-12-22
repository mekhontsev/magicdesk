package io.github.mekhontsev.magicdesk;

import java.nio.file.Path;
import java.util.Arrays;

/** Android-only operations in the calling console, never a remote executor selection. */
final class MagicDeskLinuxCli {
    static int local(String[] command) {
        try {
            if (command.length == 0 || command.length == 1 && command[0].equals("--help")) {
                System.out.print("""
                        Usage: magicdesk linux [--library DIR] COMMAND
                          inspect NAME | launches NAME | stop NAME ID
                          applications | icons REFERENCE...
                          dns --print system|preserve|IP[,IP...]
                          dns NAME POLICY [--replace]
                        Use shroot --help for portable Linux commands.
                        """);
                return 0;
            }
            String source = System.getenv(GuestRuntimeCommand.LIBRARIES_ENV);
            if (source == null || source.isEmpty()) throw new IllegalStateException("Open a MagicDesk User or Shell console");
            int uid = android.system.Os.getuid();
            GuestLaunchPlan.requireIdentity(uid);
            var paths = new RuntimeDataPaths(Path.of(java.util.Objects.requireNonNull(System.getenv("HOME"))));
            String location = System.getenv("SHROOT_LIBRARY");
            Path root = location == null || location.isEmpty() ? paths.linux() : Path.of(location);
            boolean explicitLibrary = command[0].equals("--library");
            if (explicitLibrary) {
                if (command.length < 3 || command[1].isEmpty()) throw new IllegalArgumentException("Expected --library DIR COMMAND");
                root = Path.of(command[1]);
                command = Arrays.copyOfRange(command, 2, command.length);
            } else if (!root.isAbsolute()) throw new IllegalArgumentException("SHROOT_LIBRARY must be absolute");
            if (checkDns(command)) return 0;
            root = root.toAbsolutePath().normalize();
            var images = new GuestImageTool(GuestRuntimeMain.bundle(uid, Path.of(source),
                    Path.of(System.getenv("MAGICDESK_RUNTIME"), "guest-runtime")));
            GuestLibraryLocation.prepare(root, paths, uid, images);
            var library = new GuestEnvironmentLibrary(root, !explicitLibrary, images, System.err::println);
            execute(library, command);
            return 0;
        } catch (Exception error) {
            System.err.println("magicdesk linux: " + error.getMessage());
            return 1;
        }
    }

    static void execute(GuestEnvironmentLibrary library, String[] arguments) throws Exception {
        if (arguments.length == 0) throw new IllegalArgumentException("Missing guest command");
        String command = arguments[0];
        if (command.equals("applications") && arguments.length == 1) {
            library.writeApplications(System.out);
        } else if (command.equals("icons")) {
            System.out.println(library.icons(java.util.Arrays.asList(arguments).subList(1, arguments.length)));
        } else if (command.equals("dns") && (arguments.length == 3
                || arguments.length == 4 && arguments[3].equals("--replace"))) {
            String contents = resolver(arguments[2]);
            if (contents != null) library.resolver(arguments[1], contents, arguments.length == 4);
            else library.resolve(arguments[1]);
        } else if (command.equals("inspect") && arguments.length == 2) {
            System.out.println(library.inspect(arguments[1]).toString(2));
        } else if (command.equals("launches") && arguments.length == 2) {
            System.out.println(library.launches(arguments[1]));
        } else if (command.equals("stop") && arguments.length == 3) {
            library.stop(arguments[1], arguments[2]);
            System.out.println("Stop requested for " + arguments[2]);
        } else throw new IllegalArgumentException("Invalid command. See magicdesk linux --help");
    }

    static boolean checkDns(String[] arguments) throws Exception {
        if (arguments.length < 2 || !arguments[0].equals("dns") || !(arguments[1].equals("--check") || arguments[1].equals("--print"))) return false;
        if (arguments.length != 3) throw new IllegalArgumentException("dns --print system|preserve|IP[,IP...]");
        String contents = resolver(arguments[2]);
        if (contents != null && arguments[1].equals("--print")) System.out.print(contents);
        return true;
    }

    private static String resolver(String policy) throws Exception {
        if (policy.equals("preserve")) return null;
        if (policy.equals("system")) return GuestAndroidNetwork.resolver();
        return GuestDnsConfiguration.servers(java.util.List.of(policy.split(",", -1)));
    }

    private MagicDeskLinuxCli() { }
}
