package io.github.mekhontsev.magicdesk;

import android.content.Context;
import io.github.mekhontsev.magicdesk.documents.FolderMountLease;
import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** A snapshot of one environment's Android providers, shared by all launch modes. */
public final class GuestAttachments implements Closeable {
    private final FolderMountLease folders;
    private final UsbAttachment usb;

    public GuestAttachments(Context app, String scope, int uid, ExecutorSocketEndpoint.Factory factory) throws IOException {
        folders = FolderMountLease.open(app, scope, uid, factory);
        try { usb = UsbAttachment.open(app, scope, uid, factory); }
        catch (IOException | RuntimeException | Error error) { folders.close(); throw error; }
    }

    public List<String> arguments() {
        if (usb == null) return folders.arguments();
        var arguments = new ArrayList<>(folders.arguments());
        arguments.add("--usb-provider");
        arguments.add(usb.name());
        return List.copyOf(arguments);
    }

    public boolean healthy() { return folders.healthy() && (usb == null || usb.healthy()); }

    public void retire() {
        if (usb != null) usb.retire();
        folders.retire();
    }

    @Override public void close() {
        if (usb != null) usb.close();
        folders.close();
    }
}
