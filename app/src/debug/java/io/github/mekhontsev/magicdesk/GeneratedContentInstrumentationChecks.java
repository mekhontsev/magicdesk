package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import com.termux.terminal.AndroidTerminalImages;
import com.termux.terminal.TerminalImage;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Android codecs, provider metadata and Intent grants, independent of Desktop and privileged services. */
public final class GeneratedContentInstrumentationChecks {
    private GeneratedContentInstrumentationChecks() { }

    public static void verify(Context context) throws Exception {
        verifyContentShare("<b>One &amp; two</b>");
        AndroidActivityRelayChecks.verify();
        verifyPickerSelection();
        verifyCaptureCleanup(context.getCacheDir());
        OrdinaryFileDescriptorChecks.verify(context.getCacheDir().toPath());
        DesktopMetadataObservationChecks.verify(context.getCacheDir().toPath());
        FileServiceShutdownChecks.verify(context.getCacheDir().toPath());
        verifyTransfer(context);
        for (TerminalImage.Factory factory : new TerminalImage.Factory[]{AndroidTerminalImages.FACTORY, TerminalImage.JAVA_RASTER}) {
            TerminalImage image = factory.fromArgb(2, 2, new int[]{0xffff0000, 0xff00ff00, 0x800000ff, 0});
            Uri uri = GeneratedContentProvider.publish(context, "Terminal image.png", out -> AndroidTerminalImages.writePng(image, out));
            try {
                require("image/png".equals(context.getContentResolver().getType(uri)), "PNG MIME");
                try (var cursor = context.getContentResolver().query(uri, null, null, null, null)) {
                    require(cursor != null && cursor.moveToFirst(), "export metadata");
                    require("Terminal image.png".equals(cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))), "name");
                    require(cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)) > 0, "size");
                }
                try (var input = context.getContentResolver().openInputStream(uri)) {
                    Bitmap png = BitmapFactory.decodeStream(input);
                    require(png != null && png.getWidth() == 2 && png.getHeight() == 2, "original dimensions");
                    try {
                        require(png.getPixel(0, 0) == 0xffff0000 && png.getPixel(1, 0) == 0xff00ff00
                                && png.getPixel(0, 1) == 0x800000ff && png.getPixel(1, 1) == 0, "PNG pixels/alpha");
                    } finally { png.recycle(); }
                }
                try (var ignored = context.getContentResolver().openFileDescriptor(uri, "rw")) {
                    throw new AssertionError("write grant accepted");
                } catch (FileNotFoundException expected) { }
                final var payload = AndroidContentPayload.uris("Image", List.of(new AndroidContentPayload.UriItem(uri, "image/png")),
                        List.of(), AndroidContentPayload.Origin.APPLICATION);
                for (Intent intent : new Intent[]{AndroidContentIntentAdapter.open(payload),
                        AndroidContentIntentAdapter.share(payload), FileManagerActivity.createSaveIntent(context, payload)}) {
                    require((intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0, "read grant missing");
                    require((intent.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0, "unexpected write grant");
                    require(uri.equals(intent.getClipData().getItemAt(0).getUri()), "ClipData URI");
                }
                require(AndroidContentPayload.fromSendIntent(FileManagerActivity.createSaveIntent(context, payload))
                        .uris().equals(List.of(uri)), "Files save payload");
            } finally {
                discard(context, uri);
            }
        }
    }

    static void verifyContentShare(String html) {
        for (String plain : new String[]{"", "Author-supplied text"}) {
            var payload = AndroidContentPayload.create(AndroidContentPayload.Origin.INTENT,
                    "test", "", plain, html, List.of(), List.of("text/html"), false);
            if (!plain.contentEquals(payload.toClipData().getItemAt(0).getText())) {
                throw new AssertionError("Transport changed the original plain-text slot");
            }
            Intent share = AndroidContentIntentAdapter.share(payload);
            String expected = plain.isEmpty() ? "One & two" : plain;
            if (!expected.contentEquals(share.getCharSequenceExtra(Intent.EXTRA_TEXT))
                    || !expected.contentEquals(share.getClipData().getItemAt(0).getText())
                    || !html.equals(share.getStringExtra(Intent.EXTRA_HTML_TEXT))
                    || share.hasExtra(Intent.EXTRA_STREAM) || share.getFlags() != 0) {
                throw new AssertionError("HTML share lost its text alternative or acquired a URI grant");
            }
        }
        var uris = List.of(Uri.parse("content://fixture/1"), Uri.parse("content://fixture/2"));
        for (int count = 1; count <= uris.size(); count++) {
            var selected = uris.subList(0, count);
            var items = selected.stream().map(uri -> new AndroidContentPayload.UriItem(uri, "image/png")).toList();
            Intent share = AndroidContentIntentAdapter.share(AndroidContentPayload.uris(
                    "files", items, List.of(), AndroidContentPayload.Origin.APPLICATION));
            if (!(count == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE).equals(share.getAction())
                    || (share.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0
                    || share.hasExtra(Intent.EXTRA_TEXT)
                    || !(count == 1 ? selected.get(0).equals(share.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class))
                                    : selected.equals(share.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class)))
                    || !selected.equals(AndroidContentPayload.fromSendIntent(share).uris())) {
                throw new AssertionError("Stream projection changed at " + count + " items");
            }
        }
    }

    static void verifyPickerSelection() throws Exception {
        var expected = new java.util.ArrayList<Uri>();
        Uri first = Uri.parse("content://picker/0");
        expected.add(first);
        var clip = ClipData.newRawUri("documents", first);
        var intent = new Intent().setData(first);
        intent.setClipData(clip);
        for (int i = 1; i < AndroidActivityResultData.MAX_CLIP_ITEMS; i++) {
            Uri uri = Uri.parse("content://picker/" + i);
            expected.add(uri);
            clip.addItem(new ClipData.Item(uri));
        }
        int ok = android.app.Activity.RESULT_OK;
        require(expected.equals(selected(intent, ok, null)), "document order or primary deduplication");
        clip.addItem(new ClipData.Item(Uri.parse("content://picker/overflow")));
        rejectsSelection(intent, "Too many selected files");
        require(selected(intent, android.app.Activity.RESULT_CANCELED, null) == null, "cancelled clip");
        Uri camera = Uri.parse("content://camera/output");
        require(List.of(camera).equals(selected(intent, ok, camera)), "camera returned unexpected output");
        rejectsSelection(new Intent(), "no content URI");
        for (String invalid : List.of("file:///tmp/not-a-document", "content:///missing-authority")) {
            var mixed = new Intent().setData(first);
            mixed.setClipData(ClipData.newRawUri("invalid", Uri.parse(invalid)));
            rejectsSelection(mixed, "invalid document URI");
        }
    }

    static void verifyCaptureCleanup(File cache) throws Exception {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var denied = new SecurityException("fixture revocation failure");
        var owner = new android.content.ContextWrapper(null) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getCacheDir() { return cache; }
            @Override public String getPackageName() { return "test.capture"; }
            @Override public void revokeUriPermission(Uri uri, int flags) {
                attempts.incrementAndGet();
                throw denied;
            }
        };
        var capture = GeneratedContentProvider.capture(owner);
        var file = new File(new File(cache, "capture-content"), capture.uri.getPathSegments().get(0));
        try {
            require(file.isFile(), "capture not created");
            try { capture.close(); throw new AssertionError("revocation failure lost"); }
            catch (SecurityException actual) { require(actual == denied, "wrong revocation failure"); }
            require(!file.exists(), "capture file retained after revoke failure");
            capture.close();
            require(attempts.get() == 1, "revoked the same capture twice");
        } finally {
            java.nio.file.Files.deleteIfExists(file.toPath());
        }
    }

    private static List<Uri> selected(Intent intent, int code, Uri camera) throws Exception {
        var entry = AndroidActivityResultStore.Entry.completed("test", code,
                AndroidActivityResultData.read(intent).json, List.of());
        try (var result = new AndroidActivityResultStore.ClaimedResult(entry)) {
            return result.selectedUris(camera);
        }
    }

    private static void rejectsSelection(Intent intent, String reason) throws Exception {
        try { selected(intent, android.app.Activity.RESULT_OK, null); }
        catch (IOException expected) {
            require(expected.getMessage().contains(reason), expected.toString());
            return;
        }
        throw new AssertionError("Accepted incomplete selection: " + reason);
    }

    private static void discard(Context context, Uri uri) throws IOException {
        java.nio.file.Files.deleteIfExists(new File(GeneratedContentStore.CONTENT.directory(context.getCacheDir()),
                uri.getPathSegments().get(0)).toPath());
    }

    private static void verifyTransfer(Context context) throws Exception {
        try (var unused = ContentUriTransfer.materialize(context.getCacheDir(), () -> {
            throw new AssertionError("opened a cancelled source");
        }, () -> true, 10)) { throw new AssertionError("accepted cancelled import"); }
        catch (java.io.InterruptedIOException expected) { }
        var calls = new java.util.ArrayList<String>();
        var files = new HostedContentTransfer.FilesAccess() {
            @Override public ParcelFileDescriptor open(String unused) { throw new AssertionError("unexpected export"); }
            @Override public String importFile(ParcelFileDescriptor file, String name) throws IOException {
                calls.add(name);
                if (calls.size() == 2) throw new IOException("retry");
                try (var in = new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(file.getFileDescriptor()))) {
                    require(in.read() == name.charAt(0) && in.read() == -1, "copied bytes");
                }
                return "file:///" + name;
            }
        };
        var transfer = new HostedContentTransfer(context, files, () -> false, HostedContentFormats.MIME, "test");
        Uri first = GeneratedContentProvider.publish(context, "a", out -> out.write('a'));
        try {
            Uri second = GeneratedContentProvider.publish(context, "b", out -> out.write('b'));
            try {
                var offer = transfer.offer(AndroidContentPayload.uris("test", List.of(
                        new AndroidContentPayload.UriItem(first, "application/octet-stream"),
                        new AndroidContentPayload.UriItem(second, "application/octet-stream")), List.of(),
                        AndroidContentPayload.Origin.APPLICATION));
                try (var unused = offer.open(HostedContentFormats.FILES)) { throw new AssertionError("missing rejection"); }
                catch (IOException expected) { require("retry".equals(expected.getMessage()), "wrong failure: " + expected); }
                for (int i = 0; i < 2; i++)
                    try (var in = new ParcelFileDescriptor.AutoCloseInputStream(offer.open(HostedContentFormats.FILES))) {
                        require(new String(in.readAllBytes(), StandardCharsets.UTF_8).equals("file:///a\r\nfile:///b\r\n"), "guest receipts");
                    }
                require(calls.equals(List.of("a", "b", "b")), "repeated guest import: " + calls);
                verifyGuestExportFailure(context, offer, first);
            } finally { discard(context, second); }
        } finally { discard(context, first); }
    }

    private static void verifyGuestExportFailure(Context context,
            io.github.mekhontsev.magicdesk.hosted.HostedDataSource offer, Uri previous) throws Exception {
        var files = new HostedContentTransfer.FilesAccess() {
            @Override public ParcelFileDescriptor open(String uri) throws IOException {
                if ("file:///a".equals(uri)) return context.getContentResolver().openFileDescriptor(previous, "r");
                if (!"file:///b".equals(uri)) throw new AssertionError("unexpected guest path");
                throw new IOException("guest unavailable");
            }
            @Override public String importFile(ParcelFileDescriptor file, String name) { throw new AssertionError("unexpected import"); }
        };
        var store = GeneratedContentStore.CONTENT.directory(context.getCacheDir());
        var before = java.util.Set.of(store.list());
        var transfer = new HostedContentTransfer(context, files, () -> false, HostedContentFormats.MIME, "test");
        try { transfer.receive(offer); throw new AssertionError("accepted incomplete guest list"); }
        catch (IOException expected) { require("guest unavailable".equals(expected.getMessage()), "wrong export failure: " + expected); }
        require(before.equals(java.util.Set.of(store.list())), "failed transfer retained an unshared file or removed a live one");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
