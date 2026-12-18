package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import io.github.mekhontsev.magicdesk.hosted.HostedDataSource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Streams selected content across Android providers and a selected guest file namespace. */
final class HostedContentTransfer {
    interface FilesAccess {
        ParcelFileDescriptor open(String uri) throws IOException, RemoteException;
        String importFile(ParcelFileDescriptor file, String name) throws IOException, RemoteException;
    }
    private static final int MAX_TEXT = 1024 * 1024;
    private final Context context;
    private final FilesAccess files;
    private final BooleanSupplier stopped;
    private final HostedContentFormats formats;
    private final String label;

    HostedContentTransfer(Context context, FilesAccess files, BooleanSupplier stopped,
            HostedContentFormats formats, String label) {
        this.context = context.getApplicationContext(); this.files = files;
        this.stopped = stopped; this.formats = formats; this.label = label;
    }

    AndroidContentPayload receive(HostedDataSource source) throws IOException {
        List<String> types = source.types();
        String textType = formats.textType(types);
        String text = textType == null ? "" : readText(source, textType);
        String html = types.contains(HostedContentFormats.HTML) ? readText(source, HostedContentFormats.HTML) : "";
        List<AndroidContentPayload.UriItem> items = new ArrayList<>();
        var exports = new ArrayList<GeneratedContentProvider.Export>();
        try {
            if (types.contains(HostedContentFormats.FILES)) {
                for (String value : HostedContentFormats.files(readText(source, HostedContentFormats.FILES))) {
                    Uri uri = export(HostedContentFormats.fileName(value), files.open(value), exports);
                    items.add(new AndroidContentPayload.UriItem(uri, context.getContentResolver().getType(uri)));
                }
            } else if (types.contains(HostedContentFormats.PNG)) {
                Uri uri = export("image.png", source.open(HostedContentFormats.PNG), exports);
                items.add(new AndroidContentPayload.UriItem(uri, HostedContentFormats.PNG));
            }
            return AndroidContentPayload.create(AndroidContentPayload.Origin.APPLICATION, label, "", text, html,
                    items, List.of(), false);
        } catch (RemoteException | IOException | RuntimeException | Error failure) {
            for (var file : exports) try { file.discard(); }
            catch (IOException | RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            if (failure instanceof IOException io) throw io;
            if (failure instanceof Error fatal) throw fatal;
            throw new IOException("Cannot export guest content", failure);
        }
    }

    private Uri export(String name, ParcelFileDescriptor owned, List<GeneratedContentProvider.Export> exports) throws IOException {
        if (owned == null) throw new IOException("Guest content is unavailable");
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(owned)) {
            var result = GeneratedContentProvider.export(context, name,
                    output -> ContentStreamCopy.copy(input, output, stopped, HostedDataSource.MAX_BYTES));
            exports.add(result);
            return result.uri();
        }
    }

    private String readText(HostedDataSource source, String type) throws IOException {
        try (ParcelFileDescriptor descriptor = source.open(type)) {
            if (descriptor == null) throw new IOException("Guest owner rejected " + type);
            try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
                 var bytes = new java.io.ByteArrayOutputStream()) {
                ContentStreamCopy.copy(input, bytes, stopped, MAX_TEXT);
                return bytes.toString(formats.charset(type).name());
            }
        }
    }

    HostedDataSource offer(AndroidContentPayload payload) {
        return new HostedDataSource() {
            private final List<String> types = formats.formats(payload);
            private List<String> receipts;
            private byte[] importedFiles;
            @Override public List<String> types() { return types; }
            @Override public synchronized ParcelFileDescriptor open(String type) throws IOException {
                if (!types().contains(type)) return null;
                if (type.equals(HostedContentFormats.HTML)) return HostedDataSource.bytes(payload.htmlText.getBytes(StandardCharsets.UTF_8));
                if (type.equals(HostedContentFormats.FILES)) {
                    if (importedFiles == null) {
                        if (receipts == null) receipts = new ArrayList<>();
                        // Imports are durable in the guest; a later failure must not repeat them.
                        while (receipts.size() < payload.uriItems.size()) {
                            var item = payload.uriItems.get(receipts.size());
                            try (ParcelFileDescriptor fd = materialize(item.uri)) {
                                receipts.add(files.importFile(fd, displayName(item.uri)));
                            } catch (RemoteException | RuntimeException e) { throw new IOException("Cannot import guest content", e); }
                        }
                        importedFiles = (String.join("\r\n", receipts) + "\r\n").getBytes(StandardCharsets.UTF_8);
                        receipts = null;
                    }
                    return HostedDataSource.bytes(importedFiles);
                }
                if (type.equals(HostedContentFormats.PNG)) return materialize(payload.uriItems.get(0).uri);
                return HostedDataSource.bytes(payload.text.getBytes(StandardCharsets.UTF_8));
            }
        };
    }

    private String displayName(Uri uri) {
        String name = ContentUriTransfer.displayName(context.getContentResolver(), uri, "content");
        try { return ShellFileNamePolicy.validate(name); }
        catch (IllegalArgumentException ignored) { return "content"; }
    }

    private ParcelFileDescriptor materialize(Uri uri) throws IOException {
        return ContentUriTransfer.materialize(context, uri, stopped, HostedDataSource.MAX_BYTES);
    }
}
