package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

final class ShellCommandSession implements AutoCloseable {
    private final CommandExecutor mExecutor;
    private final String mMarker;
    private final AtomicLong mResetGeneration = new AtomicLong();
    private volatile String mWorkingDirectory;
    private volatile boolean mDirectoryChangePending = true;

    ShellCommandSession(String directory) {
        this(directory, () -> ShellAccess.openOwnedStream(ShellCommandExecutor.pipeCommand(
                MagicDeskApplication.applicationContext(), true)));
    }

    ShellCommandSession(String directory, ShellCommandExecutor.StreamFactory streams) {
        this(directory, UUID.randomUUID().toString().replace("-", ""),
                marker -> new ShellCommandExecutor(marker, streams));
    }

    ShellCommandSession(String directory, CommandExecutor executor, String token) {
        this(directory, token, marker -> executor);
    }

    private ShellCommandSession(String directory, String token, java.util.function.Function<String, CommandExecutor> factory) {
        if (token == null || !token.matches("[a-zA-Z0-9]+")) {
            throw new IllegalArgumentException("invalid console session token");
        }
        mWorkingDirectory = requireDirectory(directory);
        mMarker = "__MAGICDESK_CWD_" + token + "__";
        mExecutor = factory.apply(mMarker);
    }

    String workingDirectory() { return mWorkingDirectory; }

    ShellCommandOutput.Result execute(String command) throws IOException { return execute(command, null); }

    // Serialize directory preparation, execution and state commit together.
    // close/cancel deliberately do not acquire this monitor.
    ShellCommandOutput.Result execute(String command, ShellCommandOutput.Sink stdout)
            throws IOException {
        return execute(command, stdout, () -> false);
    }

    synchronized ShellCommandOutput.Result execute(String command, ShellCommandOutput.Sink stdout,
            BooleanSupplier cancelled)
            throws IOException {
        if (command == null || command.trim().isEmpty() || command.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("missing or invalid console command");
        }
        final long generation = mResetGeneration.get();
        try {
            final var result = mExecutor.execute(wrap(command, stdout != null), stdout, cancelled);
            mWorkingDirectory = requireDirectory(result.workingDirectory());
            mDirectoryChangePending = generation != mResetGeneration.get();
            return result;
        } catch (IOException | RuntimeException error) {
            mDirectoryChangePending = true;
            throw error;
        }
    }

    void cancelCurrentCommand() {
        mResetGeneration.incrementAndGet();
        mDirectoryChangePending = true;
        mExecutor.cancelCurrent();
    }

    @Override public void close() { mExecutor.close(); }

    private static String requireDirectory(String directory) {
        if (directory == null || !directory.startsWith("/")) {
            throw new IllegalArgumentException("working directory must be absolute");
        }
        return DesktopExecWorkingDirectory.normalize(directory);
    }

    private String wrap(String command, boolean redirectStdout) {
        final String status = "__magicdesk_status_" + mMarker;
        final StringBuilder shell = new StringBuilder(status + "=0\n");
        if (mDirectoryChangePending) shell.append("cd -- ")
                .append(ShellCommandLine.quote(mWorkingDirectory)).append(" || ").append(status).append("=$?\n");
        shell.append("if [ \"$").append(status).append("\" -eq 0 ]; then\n{\n")
                // The blank line ends a trailing backslash continuation before the status assignment.
                .append(command).append("\n\n").append(status).append("=$?\n}")
                .append(redirectStdout ? "\n" : " 2>&1\n").append("fi\n");
        final String completion = "printf '" + ShellCommandOutput.delimiter(mMarker)
                + "%s\\t%s\\n' \"$" + status + "\" \"$PWD\"";
        // Each pipe has its own boundary: a fast stdout drain cannot discard
        // delayed stderr, and binary output never passes through a UTF-8 decoder.
        return shell.append(completion).append('\n').append(completion)
                .append(" >&2\nunset ").append(status).toString();
    }

    interface CommandExecutor {
        ShellCommandOutput.Result execute(String command, ShellCommandOutput.Sink stdout) throws IOException;
        default ShellCommandOutput.Result execute(String command, ShellCommandOutput.Sink stdout,
                BooleanSupplier cancelled) throws IOException {
            if (cancelled.getAsBoolean()) throw new IOException("console command was stopped");
            return execute(command, stdout);
        }
        default void cancelCurrent() { }
        default void close() { }
    }
}
