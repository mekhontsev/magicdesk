package io.github.mekhontsev.magicdesk.guestapp;

import io.github.mekhontsev.magicdesk.ByteStreams;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import io.github.mekhontsev.magicdesk.ILinuxConnection;
import io.github.mekhontsev.magicdesk.LinuxConnectionContract;
import io.github.mekhontsev.magicdesk.OperationResources;
import io.github.mekhontsev.magicdesk.UnixEndpointBroker;
import java.io.Closeable;
import java.io.IOException;
import java.util.List;

/** Client-owned optional lease; losing its host does not stop this APK's Linux. */
final class HostConnection implements Closeable {
    private final UnixEndpointBroker endpoints;
    private final String hostPackage;
    private final OperationResources resources = new OperationResources();
    private final java.nio.file.Path temporary;
    private final IBinder.DeathRecipient died = this::close;
    private boolean closed;
    private ILinuxConnection connection;
    private Grant grant = Grant.NONE;
    private boolean viewer, audio;
    final CapsuleLaunch launch;

    record Grant(List<String> arguments, boolean automation, boolean internet, String graphicsProtocol, boolean windows) {
        static final Grant NONE = new Grant(List.of(), false, false, null, false);

        boolean scoped() { return automation || internet || windows; }
    }

    HostConnection(Context context, CapsuleLaunch launch, Runnable ended) throws Exception {
        this.launch = launch;
        try (var input = context.getAssets().open("environment.json")) {
            byte[] bytes = ByteStreams.readUpTo(input, 65537);
            if (bytes.length > 65536) throw new IOException("Linux application configuration is too large");
            var config = new org.json.JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            if (config.getInt("format") != 1) throw new IOException("Unsupported Linux application configuration");
            hostPackage = config.getString("hostPackage");
        }
        int uid = context.getPackageManager().getPackageUid(hostPackage, 0);
        temporary=java.nio.file.Files.createDirectories(context.getCacheDir().toPath().resolve("tmp"));
        endpoints = new UnixEndpointBroker(uid, temporary, this::close);
        resources.reserve().attach(ended::run);
        resources.reserve().attach(endpoints::release);
    }

    Intent request(boolean privateNetwork) {
        Bundle extras = new Bundle(); extras.putBinder("endpoints", endpoints);
        if (launch.graphical()) extras.putString(LinuxConnectionContract.NEW_DISPLAY, launch.protocol());
        return new Intent(LinuxConnectionContract.ACTION).setPackage(hostPackage).putExtras(extras)
                .putExtra("sessionServices",true).putExtra("privateNetwork",privateNetwork)
                .putExtra("androidWindows",launch.mode() != CapsuleLaunch.Mode.APPLICATION);
    }

    synchronized boolean hasViewer() { return viewer && !closed; }
    synchronized boolean hasAudio() { return audio && !closed; }

    synchronized Intent viewerIntent() {
        if (!hasViewer()) throw new IllegalStateException("Display disconnected");
        Bundle extras = new Bundle();
        extras.putBinder(LinuxConnectionContract.VIEWER_CONNECTION, connection.asBinder());
        return new Intent(LinuxConnectionContract.ACTION).setPackage(hostPackage).putExtras(extras);
    }

    void accept(Intent result) throws RemoteException, IOException {
        Bundle extras = result == null ? null : result.getExtras();
        IBinder binder = extras == null ? null : extras.getBinder("connection");
        if (binder == null) throw new IOException("No Linux connection returned");
        ILinuxConnection incoming = ILinuxConnection.Stub.asInterface(binder);
        synchronized (this) {
            if (closed) { incoming.close(); throw new IOException("Linux connection cancelled"); }
            if (connection != null) throw new IOException("Linux connection already delivered");
            resources.reserve().attach(() -> { try { incoming.close(); } catch (RemoteException ignored) { } });
            binder.linkToDeath(died, 0);
            resources.reserve().attach(() -> binder.unlinkToDeath(died, 0));
            connection = incoming;
        }
        Bundle description = incoming.describe();
        var values = new java.util.HashMap<String, String>();
        values.put("pipewire", description.getString("pipewire"));
        values.put("pulse", description.getString("pulse"));
        for (String key : List.of("graphicsProtocol", "graphicsEndpoint", "display","automationEndpoint","automationToken",
                "internetEndpoint", "windowEndpoint", "windowToken"))
            if (description.containsKey(key)) values.put(key,description.getString(key));
        synchronized (this) {
            if (closed) throw new IOException("Linux connection cancelled");
            boolean x11 = "x11".equals(values.get("graphicsProtocol"));
            boolean windows = values.containsKey("windowEndpoint");
            audio = values.get("pipewire")!=null;
            viewer = description.getBoolean(LinuxConnectionContract.VIEWER_AVAILABLE) && values.containsKey("graphicsProtocol");
            if (launch.graphical() && (!viewer || !launch.protocol().equals(values.get("graphicsProtocol"))))
                throw new IOException("MagicDesk did not provide the requested viewer");
            if (windows && launch.mode() == CapsuleLaunch.Mode.APPLICATION)
                throw new IOException("Unexpected Android window grant");
            var directory = x11 || windows ? java.nio.file.Files.createTempDirectory(temporary, "connection-") : null;
            if (directory != null) resources.reserve().attach(() -> removeCredentials(directory));
            var args = LinuxConnectionContract.launchArguments(description.getInt("format"), values,
                    directory == null ? null : directory.toString());
            if (x11) {
                byte[] auth=description.getByteArray("xauthority");
                if (auth==null || auth.length==0 || auth.length>4096) throw new IOException("Invalid Xauthority grant");
                java.nio.file.Files.write(directory.resolve("Xauthority"),auth);
            }
            if (windows) java.nio.file.Files.write(directory.resolve(LinuxConnectionContract.WINDOW_TOKEN_FILE),
                    (values.get("windowToken") + "\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            grant = new Grant(args, values.containsKey("automationEndpoint"), values.containsKey("internetEndpoint"),
                    values.get("graphicsProtocol"), windows);
        }
    }

    synchronized Grant grant() { return grant; }

    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true; grant = Grant.NONE; connection = null;
        }
        resources.close();
    }

    private static void removeCredentials(java.nio.file.Path directory) {
        try {
            java.nio.file.Files.deleteIfExists(directory.resolve("Xauthority"));
            java.nio.file.Files.deleteIfExists(directory.resolve(LinuxConnectionContract.WINDOW_TOKEN_FILE));
            java.nio.file.Files.deleteIfExists(directory);
        }
        catch (IOException error) { android.util.Log.w("LinuxConnection","Cannot remove private credentials",error); }
    }
}
