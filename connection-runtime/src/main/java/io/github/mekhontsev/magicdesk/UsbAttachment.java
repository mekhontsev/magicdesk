package io.github.mekhontsev.magicdesk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.ParcelFileDescriptor;
import android.system.OsConstants;
import java.io.Closeable;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** One environment endpoint. Each accepted Shroot process owns an independent device channel. */
public final class UsbAttachment extends BroadcastReceiver implements Closeable {
    static final String AUTHORIZED = "io.github.mekhontsev.magicdesk.USB_AUTHORIZED";

    private final Context app;
    private final UsbManager manager;
    private final Set<String> models;
    private final ExecutorSocketEndpoint endpoint;
    private final Set<DeviceProvider> clients = new HashSet<>();
    private volatile boolean healthy = true;
    private boolean retired;
    private java.util.concurrent.CompletableFuture<Void> admission;

    public static UsbAttachment open(Context context, String scope, int uid,
            ExecutorSocketEndpoint.Factory factory) throws IOException {
        var selected = UsbSettings.selection(context, scope);
        return selected.isEmpty() ? null : new UsbAttachment(context, selected, uid, factory);
    }

    private UsbAttachment(Context context, Set<String> models, int uid,
            ExecutorSocketEndpoint.Factory factory) throws IOException {
        app = context.getApplicationContext();
        manager = app.getSystemService(UsbManager.class);
        this.models = models;
        endpoint = new ExecutorSocketEndpoint(uid, 5000, factory, this::accept, error -> {
            healthy = false;
            synchronized (this) { if (admission != null) admission.completeExceptionally(error); }
            android.util.Log.w("UsbAttachment", "USB endpoint stopped", error);
        });
    }

    public String name() { return endpoint.name; }
    public boolean healthy() { return healthy; }
    public synchronized void onAdmission(java.util.concurrent.CompletableFuture<Void> receipt) throws IOException {
        if (!healthy || retired) throw new IOException("USB endpoint unavailable");
        admission = receipt;
    }

    private final class Client implements Closeable {
        final DeviceProvider channel = new DeviceProvider(this);
        @Override public void close() {
            synchronized (UsbAttachment.this) {
                if (clients.remove(channel) && clients.isEmpty()) app.unregisterReceiver(UsbAttachment.this);
            }
        }
    }

    private synchronized void accept(ParcelFileDescriptor offered) throws IOException {
        if (retired || clients.size() >= 64) return;
        var channel = new Client().channel;
        if (clients.isEmpty()) {
            var filter = new IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED);
            filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
            filter.addAction(AUTHORIZED);
            app.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED);
        }
        clients.add(channel);
        try {
            for (var device : manager.getDeviceList().values()) if (eligible(device)) add(channel, device);
            channel.serveClient(offered);
            if (admission != null) admission.complete(null);
        } catch (IOException | RuntimeException | Error error) {
            channel.close();
            throw error;
        }
    }

    private boolean eligible(UsbDevice device) {
        return UsbSettings.includes(models, device) && manager.hasPermission(device);
    }

    private void add(DeviceProvider channel, UsbDevice device) {
        channel.update(device.getDeviceName(), (readOnly, reply) -> open(device, readOnly, reply));
    }

    @Override public synchronized void onReceive(Context context, Intent intent) {
        if (clients.isEmpty()) return;
        var snapshot = List.copyOf(clients);
        if (AUTHORIZED.equals(intent.getAction())) {
            // A sibling environment can obtain a grant after physical attachment.
            for (var device : manager.getDeviceList().values())
                if (eligible(device)) for (var client : snapshot) add(client, device);
            return;
        }
        UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
        if (device == null) return;
        if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction()))
            for (var client : snapshot) client.update(device.getDeviceName(), null);
        else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction()) && eligible(device))
            for (var client : snapshot) add(client, device);
    }

    // Android reads descriptors on open. Hand Linux a fresh usbfs cursor.
    private static native int rewindDevice(int fd);

    private void open(UsbDevice device, boolean readOnly, DeviceProvider.Reply reply) throws IOException {
        // UsbManager always opens read/write. Never give that authority to an O_RDONLY caller.
        if (readOnly) { reply.send(-1, OsConstants.EACCES); return; }
        UsbDeviceConnection connection;
        try {
            if (!manager.hasPermission(device)) { reply.send(-1, OsConstants.EACCES); return; }
            connection = manager.openDevice(device);
        } catch (SecurityException denied) { reply.send(-1, OsConstants.EACCES); return; }
        if (connection == null) { reply.send(-1, OsConstants.ENODEV); return; }
        try {
            int fd = connection.getFileDescriptor();
            int error = rewindDevice(fd);
            reply.send(error == 0 ? fd : -1, error);
        } finally { connection.close(); }
    }

    /** Retire admission without changing the policy of already running sessions. */
    public void retire() {
        synchronized (this) { retired = true; }
        endpoint.close();
    }

    @Override public void close() {
        retire();
        List<DeviceProvider> remaining;
        synchronized (this) { remaining = List.copyOf(clients); }
        remaining.forEach(DeviceProvider::close);
    }
}
