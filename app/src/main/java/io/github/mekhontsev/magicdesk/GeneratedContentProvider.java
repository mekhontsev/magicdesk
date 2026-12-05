package io.github.mekhontsev.magicdesk;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

/** Read-only exports and explicitly leased camera outputs, without privileged storage. */
public final class GeneratedContentProvider extends ContentProvider {
    private static final String SUFFIX = ".generated-content";
    private static final java.util.Map<String, File> CAPTURES = new java.util.HashMap<>();
    private static boolean capturesPrepared;

    static final class Capture implements AutoCloseable {
        final Uri uri;
        private final Context context;
        private final String id;
        Capture(Context context, String id) {
            this.context = context.getApplicationContext(); this.id = id;
            uri = new Uri.Builder().scheme("content").authority(context.getPackageName() + SUFFIX)
                    .appendPath(id).appendPath("Photo.jpg").build();
        }
        @Override public void close() {
            File file;
            synchronized (CAPTURES) { file = CAPTURES.remove(id); }
            if (file == null) return;
            ResourceCleanup.run(() -> context.revokeUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION), () -> {
                try { java.nio.file.Files.deleteIfExists(file.toPath()); }
                catch (IOException error) { throw new java.io.UncheckedIOException(error); }
            });
        }
    }

    static Capture capture(Context context) throws IOException {
        synchronized (CAPTURES) {
            File directory = new File(context.getCacheDir(), "capture-content");
            java.nio.file.Files.createDirectories(directory.toPath());
            if (!capturesPrepared) {
                File[] stale = directory.listFiles();
                if (stale == null) throw new IOException("Camera cache unavailable");
                for (File file : stale) java.nio.file.Files.deleteIfExists(file.toPath());
                capturesPrepared = true;
            }
            if (CAPTURES.size() >= 16) throw new IOException("Too many pending captures");
            String id = "capture-" + java.util.UUID.randomUUID();
            Capture capture = new Capture(context, id);
            File file = new File(directory, id);
            if (!file.createNewFile()) throw new IOException("Cannot create camera output");
            CAPTURES.put(id, file);
            return capture;
        }
    }

    static Uri publish(Context context, String name, GeneratedContentStore.Writer writer) throws IOException {
        return export(context, name, writer).uri();
    }

    /** Locally owned until its URI is handed to a recipient. */
    record Export(Uri uri, File file) {
        void discard() throws IOException { java.nio.file.Files.deleteIfExists(file.toPath()); }
    }

    static Export export(Context context, String name, GeneratedContentStore.Writer writer) throws IOException {
        return export(context,name,writer,GeneratedContentStore.CONTENT,"");
    }

    static Export exportArchive(Context context, String name, GeneratedContentStore.Writer writer) throws IOException {
        return export(context,name,writer,GeneratedContentStore.ARCHIVES,"archive-");
    }

    private static Export export(Context context, String name, GeneratedContentStore.Writer writer,
            GeneratedContentStore store, String prefix) throws IOException {
        String displayName = ShellFileNamePolicy.validate(name);
        File cache = context.getCacheDir();
        String id = store.publish(cache, writer, System.currentTimeMillis());
        Uri uri = new Uri.Builder().scheme("content").authority(context.getPackageName() + SUFFIX)
                .appendPath(prefix + id).appendPath(displayName).build();
        return new Export(uri, new File(store.directory(cache), id));
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        List<String> path = uri.getPathSegments();
        if (!"content".equals(uri.getScheme()) || getContext() == null
                || !(getContext().getPackageName() + SUFFIX).equals(uri.getAuthority()) || path.size() != 2) {
            throw new FileNotFoundException("invalid content URI");
        }
        try { ShellFileNamePolicy.validate(path.get(1)); }
        catch (IllegalArgumentException error) { throw new FileNotFoundException("invalid content name"); }
        if (path.get(0).startsWith("capture-")) synchronized (CAPTURES) {
            File file = CAPTURES.get(path.get(0));
            if (file == null) throw new FileNotFoundException("Camera output closed");
            return file;
        }
        if (path.get(0).startsWith("archive-")) return GeneratedContentStore.ARCHIVES.resolve(
                getContext().getCacheDir(),path.get(0).substring(8),System.currentTimeMillis());
        return GeneratedContentStore.CONTENT.resolve(getContext().getCacheDir(), path.get(0), System.currentTimeMillis());
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) {
        try { resolve(uri); }
        catch (FileNotFoundException error) { return null; }
        String name = uri.getLastPathSegment();
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null : android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT));
        return type == null ? "application/octet-stream" : type;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        try {
            File file = resolve(uri);
            Object[] row = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = uri.getLastPathSegment();
                else if (OpenableColumns.SIZE.equals(columns[i])) row[i] = file.length();
            }
            cursor.addRow(row);
        } catch (FileNotFoundException ignored) { /* Expired exports expose no metadata. */ }
        return cursor;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        synchronized (CAPTURES) {
            File file = resolve(uri);
            if (!"r".equals(mode) && !CAPTURES.containsKey(uri.getPathSegments().get(0)))
                throw new FileNotFoundException("export is read-only");
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
        }
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException("read-only"); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException("read-only");
    }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException("read-only"); }
}
