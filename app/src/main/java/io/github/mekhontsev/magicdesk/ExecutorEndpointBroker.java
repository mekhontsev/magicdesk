package io.github.mekhontsev.magicdesk;

import android.content.*;
import android.os.*;
import java.io.Closeable;
import java.io.IOException;
import io.github.mekhontsev.magicdesk.hosted.HostedProcessAdmission;
import io.github.mekhontsev.magicdesk.hosted.HostedProcessHandoff;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Executor-owned Unix admission, shared by optional Linux services, independent of privileged startup. */
final class ExecutorEndpointBroker implements Closeable {
    private final OperationResources resources = new OperationResources();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Binder lifetime = new Binder();
    final ExecutorSocketEndpoint.Factory factory;

    ExecutorEndpointBroker(Context context, CommandExecution commands, Consumer<Throwable> failed) throws IOException {
        if (commands.termux == null) { factory = commands.endpointFactory(); return; }
        var admission = HostedProcessAdmission.transfer(commands.uid);
        CompletableFuture<IExecutorUnixEndpoints> ready = new CompletableFuture<>();
        try (var receiver = new HostedProcessHandoff(context, ExecutorUnixEndpointsMain.ACTION, admission, extras -> {
            IBinder binder = extras.getBinder("endpoints");
            if (binder == null) ready.completeExceptionally(new IOException("Missing endpoint broker"));
            else ready.complete(IExecutorUnixEndpoints.Stub.asInterface(binder));
        })) {
            String command = "exec env -u LD_PRELOAD -u LD_LIBRARY_PATH CLASSPATH=" + q(context.getApplicationInfo().sourceDir)
                    + " /system/bin/app_process -Xnoimage-dex2oat / --nice-name=magicdesk-unix-admission "
                    + ExecutorUnixEndpointsMain.class.getName() + " " + q(context.getPackageName())
                    + " " + q(commands.termux.packageName) + " " + q(admission.token);
            var slot = resources.reserve();
            slot.attach(commands.start(command, "", "Linux service admission", null, (code, output, error) -> {
                IOException failure = new IOException("Executor admission exited: " + code, error);
                ready.completeExceptionally(failure);
                if (closed.compareAndSet(false, true)) {
                    try { resources.close(); }
                    finally { failed.accept(failure); }
                }
            }));
            IExecutorUnixEndpoints broker;
            try {
                // EVENT_WAIT: exact executor Binder announcement; deadline rejects startup.
                broker = ready.get(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException("Admission interrupted", error); }
            catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
                throw new IOException("Executor admission unavailable", error);
            }
            resources.reserve().attach(() -> { try { broker.close(); } catch (RemoteException ignored) { } });
            broker.retain(lifetime);
            factory = broker::open;
            if (closed.get()) throw new IOException("Executor admission closed during startup");
        } catch (IOException | RemoteException | RuntimeException error) {
            close(); throw new IOException("Cannot prepare executor admission", error);
        }
    }
    @Override public void close() { if (closed.compareAndSet(false, true)) resources.close(); }
    private static String q(String s) { return ShellCommandLine.quote(s); }
}
