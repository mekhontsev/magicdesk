package io.github.mekhontsev.magicdesk.documents;

import android.content.Context;
import io.github.mekhontsev.magicdesk.UnixSocketEndpoint;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** APK-local execution needs no shell service, terminal or active Activity. */
public record LocalLinuxCommand(String libraries, File home, Path temporary) {
    public static LocalLinuxCommand capsule(Context context) {
        return new LocalLinuxCommand(context.getApplicationInfo().nativeLibraryDir,
                context.getDataDir(), context.getCacheDir().toPath().resolve("tmp"));
    }

    public ProcessBuilder command(String... arguments) throws IOException {
        var words = new ArrayList<>(List.of(libraries + "/libshroot_cli.so",
                "--parent-pid", Integer.toString(android.os.Process.myPid())));
        words.addAll(List.of(arguments));
        return environment(new ProcessBuilder(words));
    }

    public ProcessBuilder environment(ProcessBuilder builder) throws IOException {
        builder.directory(home);
        var env = builder.environment();
        env.remove("LD_PRELOAD");
        env.remove("LD_LIBRARY_PATH");
        env.put("HOME", home.toString());
        env.put("TMPDIR", Files.createDirectories(temporary).toString());
        env.put("PATH", "/system/bin");
        env.put("TERM", "xterm-256color");
        env.put("COLORTERM", "truecolor");
        return builder;
    }

    public LinuxFileExecutor files(Path store) {
        return new LinuxFileExecutor(android.os.Process.myUid(), store.toString(), libraries,
                (name, uid, timeout, receiver) -> new UnixSocketEndpoint(name, uid, timeout, receiver, temporary),
                (args, exited) -> {
                    var sink = new File("/dev/null");
                    var helper = command(args.toArray(String[]::new)).redirectInput(sink)
                            .redirectErrorStream(true).redirectOutput(sink).start();
                    try {
                        new Thread(() -> {
                            awaitExit(helper);
                            exited.run();
                        }, "LinuxFiles-exit").start();
                    } catch (RuntimeException | Error failure) {
                        helper.destroyForcibly();
                        awaitExit(helper);
                        throw failure;
                    }
                    return helper::destroy;
                });
    }

    private static void awaitExit(Process helper) {
        boolean interrupted = false;
        // EVENT_WAIT: only process exit releases the native lock, not waiter interruption.
        while (true) {
            try { helper.waitFor(); break; }
            catch (InterruptedException ignored) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
