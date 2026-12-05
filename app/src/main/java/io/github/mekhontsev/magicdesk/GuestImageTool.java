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

    @Override public String invoke(String... arguments) throws Exception {
        if (arguments.length == 0) throw new IllegalArgumentException("Missing guest image operation");
        var command = new ArrayList<>(List.of(executable.toString(), "--parent-pid",
                Integer.toString(android.os.Process.myPid())));
        command.addAll(List.of(arguments));
        // The CLI forwards termination to its image worker before the forced-exit bound.
        var result = BoundedProcessRunner.runAttached(new ProcessBuilder(command),
                TimeUnit.HOURS.toMillis(1), GuestCommandReply.JSON_LIMIT, TimeUnit.SECONDS.toMillis(5));
        String operation = arguments[0].equals("--library") && arguments.length >= 3
                ? arguments[2] + " in " + arguments[1] : arguments[0];
        return GuestCommandReply.text(result, operation);
    }
}
