package io.github.mekhontsev.magicdesk;

import java.io.File;
import java.io.IOException;

/** Owns one cancellable non-PTY shell, preserving its environment between commands. */
final class ShellCommandExecutor
        implements ShellCommandSession.CommandExecutor {
    private final Object mStateLock = new Object();
    private final String mMarker;
    interface StreamFactory { CommandStream open() throws IOException; }
    private final StreamFactory mFactory;
    private CommandStream mStream;
    private boolean mClosed;
    private boolean mCommandActive;
    private boolean mCancelled;

    ShellCommandExecutor(String marker, boolean inheritCommandChannel) {
        this(marker, () -> ShellAccess.openOwnedStream(pipeCommand(
                MagicDeskApplication.applicationContext(), inheritCommandChannel)));
    }

    ShellCommandExecutor(String marker, StreamFactory factory) {
        mMarker = marker; mFactory = factory;
    }

    static String pipeCommand(android.content.Context context, boolean inheritCommandChannel) {
        final File helper = new File(context.getApplicationInfo().nativeLibraryDir, "libmagicdesk_pty_bridge.so");
        return (inheritCommandChannel ? "" :
                "unset MAGICDESK_COMMAND_ENDPOINT MAGICDESK_COMMAND_BUILD MAGICDESK_COMMAND_APK; ")
                + "exec " + ShellCommandLine.quote(helper.getPath())
                + " --pipe-shell " + ShellCommandLine.quote(AndroidShell.path(context));
    }

    @Override public ShellCommandOutput.Result execute(String command, ShellCommandOutput.Sink stdout)
            throws IOException {
        return execute(command, stdout, () -> false);
    }

    @Override public ShellCommandOutput.Result execute(String command, ShellCommandOutput.Sink stdout,
            java.util.function.BooleanSupplier cancelled)
            throws IOException {
        CommandStream stream;
        synchronized (mStateLock) {
            if (mClosed) throw new IOException("console shell is closed");
            if (cancelled.getAsBoolean()) throw new IOException("console command was stopped");
            mCommandActive = true;
            stream = mStream;
        }
        try {
            if (stream == null) {
                final CommandStream opened = mFactory.open();
                synchronized (mStateLock) {
                    if (!mClosed && !mCancelled) stream = mStream = opened;
                }
                // Opening may block in another process. A retired request never writes its first command.
                if (stream == null) {
                    IOException stopped = new IOException("console command was stopped");
                    closeAfterFailure(opened, stopped);
                    throw stopped;
                }
            }
            // Parse the whole request before executing it, so a large request
            // cannot deadlock its writer against output from an earlier line.
            stream.writeLine("eval " + ShellCommandLine.quote(command));
            return ShellCommandOutput.read(stream.inputStream(), mMarker, stdout);
        } catch (IOException | RuntimeException | Error error) {
            final boolean owns;
            synchronized (mStateLock) {
                owns = stream != null && mStream == stream;
                if (owns) mStream = null;
            }
            if (owns) closeAfterFailure(stream, error);
            throw error;
        } finally {
            synchronized (mStateLock) { mCommandActive = false; mCancelled = false; }
        }
    }

    @Override public void cancelCurrent() {
        final CommandStream stream;
        synchronized (mStateLock) {
            if (mClosed) return;
            mCancelled = mCommandActive;
            stream = mStream;
            mStream = null;
        }
        if (stream != null) stream.close();
    }

    @Override public void close() {
        final CommandStream stream;
        synchronized (mStateLock) {
            mClosed = true;
            stream = mStream;
            mStream = null;
        }
        if (stream != null) stream.close();
    }

    private static void closeAfterFailure(CommandStream stream, Throwable failure) {
        try { stream.close(); }
        catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
    }
}
