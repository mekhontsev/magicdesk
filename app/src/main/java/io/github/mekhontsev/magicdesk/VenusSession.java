package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.ParcelFileDescriptor;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** A session-private GPU endpoint. Only the selected executor can submit commands. */
final class VenusSession implements Closeable {
    private final Context context;
    private final String control;
    private final OperationResources resources = new OperationResources();
    private ExecutorSocketEndpoint endpoint;
    private final Process process;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CompletableFuture<String> ready = new CompletableFuture<>();

    static VenusSession start(Context context, CommandExecution commands) throws IOException {
        String lib = context.getApplicationInfo().nativeLibraryDir;
        String name = "md-venus-" + UUID.randomUUID();
        var pb = new ProcessBuilder(lib + "/libmagicdesk_venus_server.so", name, Integer.toString(commands.uid))
                .redirectErrorStream(true);
        pb.environment().remove("LD_PRELOAD");
        pb.environment().put("LD_LIBRARY_PATH", lib);
        pb.environment().put("RENDER_SERVER_EXEC_PATH", lib + "/libvirgl_render_server.so");
        final Process process;
        try { process = pb.start(); }
        catch (IOException error) { note(context, "Venus server startup: " + error.getMessage()); throw error; }
        var session = new VenusSession(context, name, process);
        try {
            new Thread(session::read, "MagicDesk-Venus").start();
            // EVENT_WAIT: native listen succeeded; driver failure, EOF or timeout rejects launch.
            String host = session.ready.get(15, TimeUnit.SECONDS);
            var slot = session.resources.reserve();
            session.endpoint = new ExecutorSocketEndpoint(commands.uid, 0, commands.endpointFactory(),
                    session::handoff, error -> {
                        note(context, "Venus endpoint: " + ShellAccess.usefulMessage(error));
                        session.close();
                    });
            slot.attach(session.endpoint);
            if (session.closed.get()) throw new IOException("Venus session closed during startup");
            session.note("listening; " + host);
            return session;
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            session.close();
            String message = "Venus server startup: " + ShellAccess.usefulMessage(
                    error.getCause() == null ? error : error.getCause());
            session.note(message);
            throw new IOException(message, error);
        }
    }

    private VenusSession(Context context, String endpoint, Process process) {
        this.context = context.getApplicationContext();
        this.control = endpoint;
        this.process = process;
    }

    private void read() {
        var log = new DiagnosticCapture(2048);
        var line = new ByteArrayOutputStream();
        String host = "Android GPU unknown";
        try (var input = process.getInputStream()) {
            byte[] bytes = new byte[2048];
            for (int n; (n = input.read(bytes)) >= 0;) {
                log.write(bytes, 0, n);
                for (int i = 0; !ready.isDone() && i < n; i++) {
                    if (bytes[i] != '\n') {
                        if (line.size() < 512) line.write(bytes[i]);
                    } else {
                        String value = line.toString(StandardCharsets.UTF_8);
                        line.reset();
                        if (value.startsWith("HOST ")) host = value.substring(5);
                        if (value.equals("READY")) ready.complete(host);
                    }
                }
            }
        } catch (IOException error) {
            if (!closed.get()) ready.completeExceptionally(error);
        } finally {
            String detail = "server stopped: " + log.text().trim();
            if (!ready.completeExceptionally(new IOException(detail)) && !closed.get()) note(detail);
        }
    }

    private void handoff(ParcelFileDescriptor client) throws IOException {
        try (var socket = new LocalSocket(LocalSocket.SOCKET_SEQPACKET)) {
            socket.connect(new LocalSocketAddress(control, LocalSocketAddress.Namespace.ABSTRACT));
            socket.setFileDescriptorsForSend(new FileDescriptor[]{client.getFileDescriptor()});
            socket.getOutputStream().write(1);
        }
    }

    String exports() { return "export " + VenusEnvironment.ENDPOINT + "=" + ShellCommandLine.quote(endpoint.name) + "\n"; }

    CommandExecution.Completion observe(CommandExecution.Completion next) {
        return (code, text, error) -> {
            if (text != null) {
                for (String line : text.split("\n"))
                    if (line.startsWith("MagicDesk Venus: ")) { note(BoundedText.prefix(line, 384)); break; }
            }
            next.complete(code, text, error);
        };
    }

    private void note(String message) {
        note(context, message);
    }

    private static void note(Context context, String message) {
        context.getSharedPreferences("graphics", Context.MODE_PRIVATE).edit()
                .putString("venus-observation", java.time.Instant.now() + " " + BoundedText.prefix(message, 2048)).apply();
    }

    static String observation(Context context) {
        return context.getSharedPreferences("graphics", Context.MODE_PRIVATE)
                .getString("venus-observation", "not observed");
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        try { resources.close(); }
        finally {
            try { process.getOutputStream().close(); } catch (IOException ignored) { }
            process.destroy();
        }
    }
}
