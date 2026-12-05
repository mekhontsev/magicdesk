package io.github.mekhontsev.magicdesk;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;

/** App-UID server process, bounded diagnostics and its private directory have one owner. */
final class HostedServerProcess {
    interface Setup { void prepare() throws IOException, android.system.ErrnoException; }

    static Closeable start(List<String> arguments, Map<String, String> environment, Path directory,
            String label, Setup setup, CommandExecution.Completion completion) throws IOException {
        Files.createDirectories(directory.getParent());
        Files.createDirectory(directory);
        try {
            setup.prepare();
            ProcessBuilder builder = new ProcessBuilder(arguments).redirectErrorStream(true);
            builder.environment().remove("LD_PRELOAD");
            builder.environment().remove("LD_LIBRARY_PATH");
            builder.environment().putAll(environment);
            ThreadFactory readers = task -> new Thread(task, label);
            return monitor(builder.start(), directory, readers, completion);
        } catch (IOException | android.system.ErrnoException | RuntimeException | Error failure) {
            try { FileTreeDeletion.deleteIfExists(directory); }
            catch (IOException | RuntimeException cleanup) { ResourceCleanup.combine(failure, cleanup); }
            if (failure instanceof Error fatal) throw fatal;
            throw new IOException("Cannot start " + label, failure);
        }
    }

    static Closeable monitor(Process process, Path directory, ThreadFactory readers,
            CommandExecution.Completion completion) throws IOException {
        try {
            process.getOutputStream().close();
            var finished = new AtomicBoolean();
            Closeable stop = () -> { if (finished.compareAndSet(false, true)) process.destroy(); };
            readers.newThread(() -> read(process, directory, finished, completion)).start();
            return stop;
        } catch (IOException | RuntimeException | Error failure) {
            try { process.destroyForcibly(); }
            catch (RuntimeException | Error cleanup) { ResourceCleanup.combine(failure, cleanup); }
            throw failure;
        }
    }

    private static void read(Process process, Path directory, AtomicBoolean finished,
            CommandExecution.Completion completion) {
        int code = -1;
        Throwable failure = null;
        var log = new DiagnosticCapture(16 * 1024);
        try (var input = process.getInputStream()) {
            byte[] bytes = new byte[8192];
            for (int n; (n = input.read(bytes)) >= 0;) log.write(bytes, 0, n);
            code = process.waitFor();
        } catch (IOException | InterruptedException | RuntimeException error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            failure = error;
        } finally {
            try { if (process.isAlive()) process.destroyForcibly(); }
            catch (RuntimeException error) { failure = ResourceCleanup.combine(failure, error); }
            finally {
                try { FileTreeDeletion.deleteIfExists(directory); }
                catch (IOException | RuntimeException error) {
                    failure = ResourceCleanup.combine(failure, error);
                }
            }
        }
        if (finished.compareAndSet(false, true))
            completion.complete(failure == null ? code : -1, log.text(), failure);
    }

    private HostedServerProcess() { }
}
