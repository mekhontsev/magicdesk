package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Launch admission only. Each connected guest gets its own identity, bus and lifetime. */
final class LinuxAutomationLaunch implements Closeable {
    record Target(LinuxBusConnection bus, String graphicsId, String environment, int uid, LinuxAutomationLaunch owner) { }
    private static final Map<String, Target> TARGETS = new ConcurrentHashMap<>();
    private final Set<LinuxBusConnection> connections = ConcurrentHashMap.newKeySet();
    private final LinuxSocketAdmissions admissions = new LinuxSocketAdmissions("Linux automation admission");
    private final OperationResources resources = new OperationResources();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final String token;
    private String helper;
    private ExecutorSocketEndpoint endpoint;
    private ExecutorSocketEndpoint.Factory factory;

    private LinuxAutomationLaunch() {
        byte[] random = new byte[32]; new java.security.SecureRandom().nextBytes(random);
        token = java.util.HexFormat.of().formatHex(random);
    }
    LinuxAutomationLaunch(Context context, CommandExecution commands, String graphicsId, String environment) throws IOException {
        this();
        helper = context.getApplicationInfo().nativeLibraryDir + "/libmagicdesk_linux_settings.so";
        try {
            var brokerSlot = resources.reserve();
            var broker = new ExecutorEndpointBroker(context, commands, ignored -> close()); brokerSlot.attach(broker);
            open(commands.uid,broker.factory,graphicsId,environment);
        } catch (IOException | RuntimeException error) { close(); throw error; }
    }

    LinuxAutomationLaunch(int uid, ExecutorSocketEndpoint.Factory factory,String graphicsId,String environment) throws IOException {
        this();
        try { open(uid,factory,graphicsId,environment); }
        catch (IOException | RuntimeException error) { close(); throw error; }
    }

    private void open(int uid,ExecutorSocketEndpoint.Factory source,String graphicsId,String environment) throws IOException {
        factory = source;
        var endpointSlot = resources.reserve();
        endpoint = new ExecutorSocketEndpoint(uid, 5000, source,
                fd -> offer(fd, uid, graphicsId, environment), ignored -> close());
        endpointSlot.attach(endpoint);
        if (closed.get()) throw new IOException("Linux automation admission closed");
    }

    void describe(android.os.Bundle description) {
        description.putString("automationEndpoint",endpoint.name);
        description.putString("automationToken",token);
    }

    private void offer(ParcelFileDescriptor fd, int uid, String graphicsId, String environment) throws IOException {
        final LinuxBusConnection connection;
        synchronized (connections) {
            if (closed.get() || connections.size() >= 16) return;
            ParcelFileDescriptor owned = ParcelFileDescriptor.dup(fd.getFileDescriptor());
            try { connection = new LinuxBusConnection(owned, this::forget); }
            catch (IOException | RuntimeException error) { owned.close(); throw error; }
            connections.add(connection);
        }
        try { if (!admissions.offer(() -> admit(connection, uid, graphicsId, environment))) connection.close(); }
        catch (RuntimeException error) { connection.close(); throw error; }
    }

    private void forget(LinuxBusConnection connection) {
        synchronized (connections) {
            TARGETS.remove(connection.id);
            connections.remove(connection);
        }
    }

    private void admit(LinuxBusConnection connection, int uid, String graphicsId, String environment) {
        boolean published = false;
        try {
            connection.admit(token.getBytes(StandardCharsets.US_ASCII));
            synchronized (connections) {
                if (closed.get() || !connection.alive()) return;
                TARGETS.put(connection.id, new Target(connection, graphicsId, environment, uid, this));
                published = true;
            }
        } catch (IOException error) {
            if (closed.get()) return;
            android.util.Log.w("MagicDeskLinuxAutomation", "Guest admission failed", error);
            CompatibilityDiagnostics.record("LINUX-AUTOMATION-002", "Linux automation connection failed",
                    ShellAccess.usefulMessage(error), error);
        } finally { if (!published) connection.close(); }
    }

    String exports() {
        if (closed.get()) return "";
        String privateBus = "";
        for (LinuxBusConnection connection : connections) {
            privateBus = connection.privateBusAddress();
            if (!privateBus.isEmpty()) break;
        }
        return TerminalLaunchEnvironment.exports(Map.of("MAGICDESK_AUTOMATION_SOCKET", endpoint.name,
                "MAGICDESK_AUTOMATION_TOKEN", token, "MAGICDESK_AUTOMATION_HELPER", helper,
                "MAGICDESK_SESSION_BUS_ADDRESS", privateBus));
    }

    static Target target(String id) throws IOException {
        Target target = TARGETS.get(id);
        if (target == null || !target.bus.alive()) throw new IOException("Unknown or ended Linux session: " + id);
        return target;
    }
    static JSONArray targets() throws JSONException {
        JSONArray list = new JSONArray();
        for (Target target : TARGETS.values()) if (target.bus.alive()) list.put(new JSONObject()
                .put("sessionId", target.bus.id).put("backend", "atspi").put("graphicsSessionId", target.graphicsId)
                .put("environment", target.environment).put("executorUid", target.uid));
        return list;
    }
    ExecutorSocketEndpoint endpoint(Target target, ExecutorSocketEndpoint.Sink sink, java.util.function.Consumer<Throwable> failed) throws IOException {
        if (closed.get() || !target.bus.alive()) throw new IOException("Linux session ended");
        return new ExecutorSocketEndpoint(target.uid, 5000, factory, sink, failed);
    }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        final List<LinuxBusConnection> owned;
        synchronized (connections) { owned = List.copyOf(connections); }
        ResourceCleanup.run(resources::close, admissions::close,
                () -> ResourceCleanup.all(owned, LinuxBusConnection::close, null));
    }
}
