package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;
import io.github.mekhontsev.magicdesk.documents.LinuxFileAccess;
import io.github.mekhontsev.magicdesk.documents.PhoneStorage;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/** App-owned commands; MCP and inherited shell channels are adapters, not service owners. */
final class AutomationCommandRuntime implements AutoCloseable {
    private static AutomationCommandRuntime sCurrent;
    final AutomationCommands commands;
    private final Context mContext;
    private final Set<Socket> mClients = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor mWorkers = pool(8, "MagicDeskCliCommand");
    private final ThreadPoolExecutor mOwners = pool(32, "MagicDeskCliOwner");

    private ServerSocket mServer;
    private String mKey;
    private final AutomationCommandLeases<DesktopAutomationConsoleSessions> mLeases;
    private volatile boolean mClosed;
    private PreparedCommands mLocal, mShell;

    private static ThreadPoolExecutor pool(int limit, String name) {
        return new ThreadPoolExecutor(0, limit, 30, TimeUnit.SECONDS, new SynchronousQueue<>(),
                runnable -> TcpListener.daemon(runnable, name));
    }

    private AutomationCommandRuntime(Context context) {
        mContext = context.getApplicationContext();
        commands = new AutomationCommands(mContext);
        mLeases = new AutomationCommandLeases<>(sessions -> {
            commands.revokePointer(sessions);
            sessions.closeAll();
        });
    }

    static synchronized AutomationCommandRuntime get(Context context) {
        if (sCurrent == null) sCurrent = new AutomationCommandRuntime(context);
        return sCurrent;
    }

    static void closeCurrent() {
        final AutomationCommandRuntime runtime;
        synchronized (AutomationCommandRuntime.class) { runtime = sCurrent; sCurrent = null; }
        if (runtime != null) runtime.close();
    }

    synchronized void prepareShell(IShellCommandService service) throws IOException {
        mShell = prepare(mShell, java.util.Objects.requireNonNull(service));
    }

    synchronized void prepareLocal() throws IOException {
        mLocal = prepare(mLocal, null);
    }

    // The executor owns admission. Each new console captures whether to advertise
    // it; a previous console can still open its first decoder after a toggle.
    private record PreparedCommands(IBinder owner, boolean enabled, VideoProvider video) {
        void close() { if (video != null) video.close(); }
    }

    private PreparedCommands prepare(PreparedCommands previous, IShellCommandService service) throws IOException {
        if (mClosed) throw new IOException("MagicDesk command runtime is closed");
        IBinder owner = service == null ? null : service.asBinder();
        boolean enabled = VideoDecoding.enabled(mContext);
        boolean reuse = previous != null && previous.owner == owner;
        if (reuse && previous.enabled == enabled) return previous;
        String channel = endpoint();
        VideoProvider retained = reuse ? previous.video : null;
        VideoProvider video = retained;
        boolean published = false;
        try {
            if (enabled && video == null) {
                video = service == null ? VideoProvider.local() :
                        VideoProvider.open(service.uid(), (name, uid, timeout, receiver) ->
                                service.openUnixEndpoint(name, uid, timeout, true, receiver));
            }
            String name = enabled && video != null ? video.name() : null;
            if (service == null) CommandShellEnvironment.configureLocal(mContext, channel, name);
            else service.configureCommandEnvironment(channel, mContext.getApplicationInfo().sourceDir, name);
            published = true;
        } catch (RemoteException error) {
            throw new IOException("Cannot configure Shell commands", error);
        } finally {
            if (!published && video != null && video != retained) video.close();
        }
        if (!reuse && previous != null) previous.close();
        return new PreparedCommands(owner, enabled, video);
    }

    String prepareTermux(TermuxIntegration.Endpoint termux) {
        termux.requireAvailable();
        try {
            return CommandShellEnvironment.termuxSetup(endpoint(), mContext.getApplicationInfo().sourceDir,
                    mContext.getApplicationInfo().nativeLibraryDir);
        } catch (IOException error) {
            throw new IllegalStateException("Cannot prepare the local command channel", error);
        }
    }

    private synchronized String endpoint() throws IOException {
        if (mClosed) throw new IOException("MagicDesk command runtime is closed");
        if (mServer == null) {
            final byte[] key = new byte[32];
            new SecureRandom().nextBytes(key);
            final String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(key);
            mServer = TcpListener.open(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 8, false,
                    server -> TcpListener.daemon(() -> accept(server), "MagicDeskCliAccept").start());
            mKey = encoded;
        }
        return mServer.getLocalPort() + ":" + mKey;
    }

    private void accept(ServerSocket server) {
        while (!mClosed) {
            try {
                final Socket client = server.accept();
                synchronized (this) {
                    if (mClosed) { client.close(); return; }
                    mClients.add(client);
                }
                boolean handedOff = false;
                try {
                    mWorkers.execute(() -> handle(client));
                    handedOff = true;
                } catch (java.util.concurrent.RejectedExecutionException busy) {
                    // The CLI has no response frame until its handshake has been read.
                } catch (RuntimeException error) {
                    if (!mClosed) Log.w("MagicDeskCli", "Could not start command worker", error);
                } finally {
                    if (!handedOff) {
                        mClients.remove(client);
                        try { client.close(); } catch (IOException ignored) { }
                    }
                }
            } catch (IOException error) {
                if (!mClosed) Log.w("MagicDeskCli", "Command channel stopped", error);
                return;
            }
        }
    }

    private void handle(Socket client) {
        boolean retained = false;
        try {
            if (!client.getInetAddress().isLoopbackAddress()) return;
            // Bound only the local protocol handshake, not execution of a long-running command.
            client.setSoTimeout(5_000);
            final DataInputStream input = new DataInputStream(client.getInputStream());
            final int framing = input.readInt();
            if (framing == AutomationCliWire.MAGIC) {
                retained = handleCli(client, input);
                return;
            }
            final JSONObject request = AutomationCommandWire.read(input, framing, AutomationCommandWire.REQUEST_LIMIT);
            final boolean keyMatches = MessageDigest.isEqual(mKey.getBytes(StandardCharsets.UTF_8),
                    request.optString("key").getBytes(StandardCharsets.UTF_8));
            if (mClosed) return;
            final var lease = keyMatches ? null : mLeases.acquire(request.optString("key"), client);
            final DesktopAutomationResult result;
            try {
                client.setSoTimeout(0);
                if (!BuildConfig.SOURCE_ID.equals(request.optString("build"))) {
                    result = DesktopAutomationResult.failure(DesktopAutomationErrorCode.HOST_UNAVAILABLE,
                            "CLI build differs from the running MagicDesk process; reopen MagicDesk", false);
                } else if (lease == null) {
                    result = commands.execute(request.getString("name"), request.getJSONObject("arguments"));
                } else {
                    result = commands.execute(request.getString("name"), request.getJSONObject("arguments"), lease.requireActive());
                }
                AutomationCommandWire.write(client.getOutputStream(), encode(result), AutomationCommandWire.RESPONSE_LIMIT);
            } finally { if (lease != null) lease.release(client); }
        } catch (IOException | JSONException | RuntimeException error) {
            if (!mClosed) Log.w("MagicDeskCli", "Command channel request failed", error);
        } finally {
            if (!retained) {
                mClients.remove(client);
                try { client.close(); } catch (IOException ignored) { }
            }
        }
    }

    private boolean handleCli(Socket client, DataInputStream input) throws IOException {
        int operation = input.readInt();
        String key = AutomationCliWire.read(input, 128);
        String build = AutomationCliWire.read(input, 128);
        if (!BuildConfig.SOURCE_ID.equals(build)) throw new IOException("CLI build differs from MagicDesk; reopen the launch");
        var output = new DataOutputStream(client.getOutputStream());
        if (operation == AutomationCliWire.LEASE || operation == AutomationCliWire.PHONE_STORAGE
                || operation == AutomationCliWire.STORE_ACCESS) {
            if (!MessageDigest.isEqual(mKey.getBytes(StandardCharsets.UTF_8), key.getBytes(StandardCharsets.UTF_8)))
                throw new IOException("Invalid command owner");
            if (operation != AutomationCliWire.LEASE) {
                int executor = input.readInt();
                boolean app = executor == android.os.Process.myUid();
                if (!app && executor != ShellAccess.SHELL_UID && executor != ShellAccess.ROOT_UID)
                    throw new IOException("Unknown Linux executor");
                if (operation == AutomationCliWire.STORE_ACCESS) {
                    String store = AutomationCliWire.read(input, 4096);
                    if (!store.startsWith("/")) throw new IOException("Expected absolute Linux store");
                    String scope = GuestLaunchSettings.scope(CommandExecution.linuxScope(app, executor), store);
                    final Closeable access;
                    try { access = LinuxFileAccess.command(scope); }
                    catch (IOException busy) {
                        AutomationCliWire.write(output, busy.getMessage());
                        return false;
                    }
                    retainOwner(client, input, access);
                    AutomationCliWire.write(output, "");
                    return true;
                }
                String path;
                try { path = PhoneStorage.primary(mContext, app).getPath(); }
                catch (IOException | SecurityException unavailable) { path = ""; }
                AutomationCliWire.write(output, path);
                return false;
            }
            var consoles = new DesktopAutomationConsoleSessions(false);
            var lease = mLeases.create(client, () -> !mClosed, consoles);
            retainOwner(client, input, lease::close);
            output.writeInt(0);
            AutomationCliWire.write(output, lease.key);
            return true;
        }
        if (operation != AutomationCliWire.INVOKE) throw new IOException("Invalid CLI operation");
        var lease = mLeases.acquire(key, client);
        try {
            client.setSoTimeout(120_000);
            AutomationCliWire.serve(input, output, (name, args) ->
                    encode(commands.execute(name, args, lease.requireActive())));
        } finally { lease.release(client); }
        return false;
    }

    // Long-lived native owners must not occupy workers needed to execute their commands.
    private void retainOwner(Socket client, DataInputStream input, Closeable resource) throws IOException {
        try {
            client.setSoTimeout(0);
            mOwners.execute(() -> {
                try (client; resource) {
                    // EVENT_WAIT: owner EOF or runtime shutdown releases access without polling.
                    input.read();
                } catch (IOException ignored) {
                } finally {
                    mClients.remove(client);
                }
            });
        } catch (IOException | RuntimeException | Error error) {
            try { resource.close(); } catch (IOException failed) { error.addSuppressed(failed); }
            throw error;
        }
    }

    private static JSONObject encode(DesktopAutomationResult result) throws JSONException {
        var encoded = result.toJson();
        if (result.image != null) encoded.put("image", new JSONObject()
                .put("mimeType", result.image.mimeType).put("data", result.image.base64Data));
        return encoded;
    }

    @Override public void close() {
        synchronized (this) {
            if (mClosed) return;
            mClosed = true;
            if (mServer != null) {
                try { mServer.close(); } catch (IOException error) { Log.w("MagicDeskCli", "Close listener", error); }
            }
            for (Socket socket : mClients) {
                try { socket.close(); } catch (IOException ignored) { }
            }
            mClients.clear();
        }
        ResourceCleanup.run(() -> { if (mLocal != null) mLocal.close(); },
                () -> { if (mShell != null) mShell.close(); },
                mWorkers::shutdownNow, mOwners::shutdownNow, mLeases::close, commands::close);
    }
}
