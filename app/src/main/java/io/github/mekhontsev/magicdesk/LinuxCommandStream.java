package io.github.mekhontsev.magicdesk;

import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Existing pipe-shell relay, launched inside one captured Linux session. No second job protocol. */
final class LinuxCommandStream implements CommandStream {
    private final OperationResources resources = new OperationResources();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CompletableFuture<ExecutorSocketChannel> ready = new CompletableFuture<>();
    private final LinuxAutomationLaunch.Target target;
    private OperationResources.Slot owner;
    private ExecutorSocketChannel channel;

    LinuxCommandStream(LinuxAutomationLaunch.Target target) throws IOException {
        this.target = target;
        String token = PtyBridgeHello.newToken();
        try (var admissions = new LinuxSocketAdmissions("Linux console admission")) {
            owner = target.bus().retain(this);
            var endpointSlot = resources.reserve();
            ExecutorSocketEndpoint endpoint = target.owner().endpoint(target, fd -> offer(admissions, fd, token),
                    error -> { ready.completeExceptionally(error); close(); });
            endpointSlot.attach(endpoint);
            JSONObject context = target.bus().context();
            String helper = context.getString("pipeHelper"), shell = context.getString("shell");
            if (helper.isEmpty()) throw new IOException("Linux console helper unavailable");
            String address = endpoint.name;
            if (target.uid() == 0 && context.getLong("guestUid") != 0)
                throw new IOException("Delegated root guest console endpoint is not mapped");
            target.bus().request(6, 0, new JSONObject().put("argv", new JSONArray().put(helper).put("--pipe-unix")
                    .put(address).put(token).put(shell)).put("environment", new JSONArray()), 5000);
            channel = LinuxBusConnection.await(ready, 5000);
            endpointSlot.close();
            if (closed.get()) throw new IOException("Linux console closed during startup");
        } catch (IOException | JSONException | RuntimeException error) {
            close(); throw new IOException("Cannot open Linux console: " + ShellAccess.usefulMessage(error), error);
        }
    }

    private void offer(LinuxSocketAdmissions admissions, ParcelFileDescriptor fd, String token) throws IOException {
        if (ready.isDone()) return;
        var socket = ParcelFileDescriptor.dup(fd.getFileDescriptor());
        ExecutorSocketChannel peer;
        try { peer = new ExecutorSocketChannel(socket); }
        catch (IOException | RuntimeException error) { socket.close(); throw error; }
        var slot = resources.reserve();
        slot.attach(peer);
        try {
            if (!admissions.offer(() -> {
                boolean selected = false;
                try {
                    peer.readTimeout(PtyBridgeHello.PEER_TIMEOUT_MS);
                    if (ready.isDone() || !PtyBridgeHello.command(new DataInputStream(peer.input)::readFully, token)) return;
                    peer.readTimeout(0);
                    selected = ready.complete(peer);
                } catch (IOException rejected) {
                    // A candidate has not established ownership; the original startup deadline remains in force.
                } finally { if (!selected) slot.close(); }
            })) slot.close();
        } catch (RuntimeException error) { slot.close(); throw error; }
    }
    @Override public InputStream inputStream() throws IOException { requireCurrent(); return channel.input; }
    @Override public void writeLine(String line) throws IOException {
        requireCurrent(); channel.output.write((line + "\n").getBytes(StandardCharsets.UTF_8)); channel.output.flush();
    }
    private void requireCurrent() throws IOException {
        if (closed.get() || !target.bus().alive()) { close(); throw new IOException("Linux session ended"); }
    }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        ready.completeExceptionally(new IOException("Linux console closed"));
        try { resources.close(); }
        finally { if (owner != null) owner.close(); }
    }
}
