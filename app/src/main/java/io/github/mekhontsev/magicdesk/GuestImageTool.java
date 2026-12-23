package io.github.mekhontsev.magicdesk;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Out-of-process native CLI; ART owns only Android-side presentation and cancellation. */
final class GuestImageTool implements GuestEnvironmentLibrary.Images {
    private final Path executable;

    GuestImageTool(Path bundle) {
        executable = bundle.resolve("libshroot_cli.so");
    }

    /** Resolve only the Android helper scope. Shroot still receives the original
     * name and validates it under the library lock, including for removal. */
    String exclusiveStore(String library, String operation, String target, String runtime) throws Exception {
        if (System.getenv(MagicDeskCli.ENDPOINT_ENV) == null) return null;
        return exclusiveStore(library, operation, target, args -> run(null, runtime, args));
    }

    static String exclusiveStore(String library, String operation, String target,
                                 GuestEnvironmentLibrary.Images images) throws Exception {
        if (target.isEmpty() || target.equals("--help")) return null;
        switch (operation) {
            case "backup", "remove", "resolver" -> {
                if (!target.contains("/") && !target.equals(".") && !target.equals("..")) {
                    String path = library == null ? images.invoke("path", target)
                            : images.invoke("--library", library, "path", target);
                    if (!path.startsWith("/") || !path.endsWith("\n"))
                        throw new java.io.IOException("Invalid Linux store path");
                    return path.substring(0, path.length() - 1);
                }
            }
            case "maintain" -> { } // Always takes a store, never a library name.
            default -> { return null; }
        }
        Path path = Path.of(target);
        // Keep absolute catalog paths in the executor's namespace, including Android path aliases.
        if (path.isAbsolute() && path.equals(path.normalize())) return path.toString();
        return path.toRealPath().toString();
    }

    @Override public String invoke(String... arguments) throws Exception {
        if (arguments.length == 0) throw new IllegalArgumentException("Missing guest image operation");
        int at = arguments[0].equals("--library") ? 2 : 0;
        String store = arguments.length <= at + 1 ? null : exclusiveStore(
                at == 0 ? null : arguments[1], arguments[at], arguments[at + 1], "");
        return run(store, "", arguments);
    }

    private String run(String store, String runtime, String... arguments) throws Exception {
        var command = new ArrayList<String>();
        if (store != null) command.addAll(List.of(System.getenv("MAGICDESK_COMMAND_BRIDGE"), "--store-access", store));
        command.addAll(List.of(executable.toString(), "--parent-pid", Integer.toString(android.os.Process.myPid())));
        if (!runtime.isEmpty()) command.addAll(List.of("--runtime", runtime));
        command.addAll(List.of(arguments));
        // The CLI forwards termination to its image worker before the forced-exit bound.
        var result = BoundedProcessRunner.runAttached(new ProcessBuilder(command),
                TimeUnit.HOURS.toMillis(1), GuestCommandReply.JSON_LIMIT, TimeUnit.SECONDS.toMillis(5));
        String operation = arguments[0].equals("--library") && arguments.length >= 3
                ? arguments[2] + " in " + arguments[1] : arguments[0];
        return GuestCommandReply.text(result, operation);
    }
}
