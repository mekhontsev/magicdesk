package io.github.mekhontsev.magicdesk;

import android.content.Context;
import java.io.IOException;
import java.util.function.Consumer;

/** Signals one captured incarnation, using its existing authorized execution boundary. */
final class ProcessControl {
    enum Executor { NONE, SERVICE, TERMUX }

    static Executor executor(SystemProcessSnapshot process, int ownUid, int profile, int serviceUid, int termuxUid) {
        if (process.pid <= 1 || process.startTicks <= 0 || process.uid == ownUid
                || process.uid != 2000 && (process.uid / 100000 != profile || process.uid % 100000 < 10000))
            return Executor.NONE;
        if (termuxUid >= 0 && process.uid == termuxUid) return Executor.TERMUX;
        return serviceUid == 0 || serviceUid == 2000 && process.uid == serviceUid
                ? Executor.SERVICE : Executor.NONE;
    }

    private static Executor executor(Context context, SystemProcessSnapshot process, TermuxIntegration.Endpoint endpoint) {
        final var service = ShellAccess.currentSnapshot();
        return executor(process, android.os.Process.myUid(), AppProfile.current(context).userId,
                service.isReady() ? service.uid : -1, endpoint.available() ? endpoint.uid : -1);
    }

    static boolean allowed(Context context, SystemProcessSnapshot process) {
        return executor(context, process, TermuxIntegration.inspect(context)) != Executor.NONE;
    }

    static void signal(Context context, SystemProcessSnapshot process, boolean force, Consumer<Throwable> callback) {
        final var endpoint = TermuxIntegration.inspect(context);
        final var executor = executor(context, process, endpoint);
        if (executor == Executor.NONE) { callback.accept(new SecurityException("No authorized process signal executor")); return; }
        final String command = ShellCommandLine.quote(context.getApplicationInfo().nativeLibraryDir
                + "/libmagicdesk_process_signal.so") + " " + process.pid + " " + process.uid + " "
                + process.startTicks + " " + (force ? 9 : 15);
        if (executor == Executor.TERMUX) {
            try {
                TermuxIntegration.runBackgroundShellCommandForResult(context, endpoint, command,
                        "MagicDesk process signal", endpoint.homeDirectory, 5000, (result, error) ->
                        callback.accept(error != null ? error : result != null && result.success() ? null
                                : new IOException(result == null ? "Missing command result" : result.usefulMessage())));
            } catch (RuntimeException error) { callback.accept(error); }
        } else {
            TaskCommandQueue.execute(() -> {
                Throwable failure;
                try {
                    final var result = ShellAccess.executeCommand(command);
                    failure = result.exitCode == 0 ? null : new IOException(result.output);
                } catch (IOException | RuntimeException error) { failure = error; }
                callback.accept(failure);
            });
        }
    }
    private ProcessControl() { }
}
