package io.github.mekhontsev.magicdesk;

import android.content.Context;
import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** An explicitly selected command identity, captured once and never silently elevated or replaced. */
final class CommandExecution {
    private static final ExecutorService WORK = Executors.newCachedThreadPool(r -> new Thread(r, "CommandExecution"));
    static void dispatch(Runnable command) { WORK.execute(command); }
    interface Completion { void complete(int exitCode, String output, Throwable error); }
    interface DetailedCompletion { void complete(ShellCommandOutput.Result result, Throwable error); }
    final DesktopExecBackend backend;
    final TermuxIntegration.Endpoint termux;
    final int uid;
    final String scope;
    final String home;
    private final Context context;

    CommandExecution(Context context, DesktopExecBackend backend) {
        this.context = context.getApplicationContext();
        this.backend = backend;
        if (backend == DesktopExecBackend.TERMUX) {
            termux = TermuxIntegration.inspect(context);
            termux.requireAvailable();
            uid = termux.uid;
            scope = termux.packageName;
            home = termux.homeDirectory;
        } else if (backend == DesktopExecBackend.APP) {
            termux = null;
            uid = android.system.Os.getuid();
            scope = linuxScope(true, uid);
            home = paths().home().toString();
        } else {
            uid = ShellAccess.currentSnapshot().readyUidOr(-1);
            if (uid < 0) throw new IllegalStateException("Privileged command service is unavailable");
            termux = null;
            scope = linuxScope(false, uid);
            home = paths().home().toString();
        }
    }

    static String linuxScope(boolean app, int uid) {
        return (app ? "app:" : "shell:") + uid;
    }

    Closeable start(String command, String directory, String label, String stdin, Completion completion) {
        return start(command, directory, stdin, null, (result, error) -> completion.complete(
                result == null ? -1 : result.exitCode(), result == null ? "" : result.output(), error));
    }

    void requireCurrent() {
        if (termux != null) {
            var current = TermuxIntegration.inspect(context);
            current.requireAvailable();
            if (current.uid != uid || !current.packageName.equals(scope))
                throw new IllegalStateException("Termux identity changed");
        } else if (backend == DesktopExecBackend.APP) {
            if (android.system.Os.getuid() != uid) throw new IllegalStateException("Application identity changed");
        } else if (ShellAccess.currentSnapshot().readyUidOr(-1) != uid)
            throw new IllegalStateException("The command service identity changed");
    }

    String shell() {
        return termux == null ? AndroidShell.path(context) : termux.homeDirectory + "/../usr/bin/bash";
    }

    ExecutorSocketEndpoint.Factory endpointFactory() {
        if (backend == DesktopExecBackend.TERMUX) throw new IllegalStateException("Termux admission requires its broker");
        return (name, targetUid, timeout, receiver) -> {
            requireCurrent();
            if (targetUid != uid) throw new SecurityException("Wrong executor identity");
            return backend == DesktopExecBackend.APP
                    ? new UnixSocketEndpoint(name, uid, timeout, receiver, java.nio.file.Path.of(temporaryDirectory()))
                    : ShellAccess.openExecutorEndpoint(name, uid, timeout, receiver);
        };
    }

    RuntimeDataPaths paths() {
        if (termux!=null) throw new IllegalStateException("Termux owns its data layout");
        return RuntimeDataPaths.selected(uid, context.getDataDir().toPath());
    }

    String temporaryDirectory() {
        return termux != null ? termux.homeDirectory + "/../usr/tmp"
                : paths().temporary().toString();
    }

    ShellCommandSession session(String directory) { return session(directory, true); }

    ShellCommandSession session(String directory, boolean inheritCommandChannel) {
        requireCurrent();
        return new ShellCommandSession(directory == null || directory.isEmpty() ? home : directory,
                () -> openStream(inheritCommandChannel));
    }

    CommandStream openStream(boolean inheritCommandChannel) throws IOException {
        requireCurrent();
        return switch (backend) {
            case SHELL -> ShellAccess.openOwnedStream(ShellCommandExecutor.pipeCommand(context, inheritCommandChannel), uid);
            case APP -> new LocalCommandStream(context, inheritCommandChannel);
            case TERMUX -> new TermuxCommandStream(context, termux, inheritCommandChannel);
        };
    }

    Closeable start(String command, String directory, String stdin, ShellCommandOutput.Sink stdout,
            DetailedCompletion completion) {
        AtomicBoolean closed = new AtomicBoolean();
        var owner = startTracked(command, directory, stdin, stdout, (result, failure) -> {
            if (!closed.get()) completion.complete(result, failure);
        });
        return () -> { closed.set(true); owner.close(); };
    }

    /** Resource owners still need the completion notification after cancellation. */
    Closeable startTracked(String command, String directory, String stdin, ShellCommandOutput.Sink stdout,
            DetailedCompletion completion) {
        ShellCommandSession session = session(directory);
        dispatch(() -> {
            ShellCommandOutput.Result result = null;
            Throwable failure = null;
            try (session) {
                requireCurrent();
                result = session.execute(invocation(shell(), command, stdin), stdout);
            } catch (IOException | RuntimeException error) {
                result = null;
                failure = error;
            } catch (Error error) {
                completion.complete(null, error);
                throw error;
            }
            completion.complete(result, failure);
        });
        return session::close;
    }

    static String invocation(String shell, String command, String stdin) {
        // exec/exit belong to the child shell, not the transport's completion boundary.
        return (stdin == null ? "" : "printf '%s' " + ShellCommandLine.quote(stdin) + " | ")
                + ShellCommandLine.quote(shell) + " -c " + ShellCommandLine.quote(command)
                + (stdin == null ? " </dev/null" : "");
    }
}
