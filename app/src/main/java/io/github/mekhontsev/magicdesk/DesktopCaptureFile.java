package io.github.mekhontsev.magicdesk;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

enum DesktopCaptureFile {
    SCREENSHOT("Pictures/Screenshots", ".png", "image/png"),
    RECORDING("Movies/MagicDesk", ".mp4", "video/mp4");

    private final String directory, extension, mimeType;

    DesktopCaptureFile(String directory, String extension, String mimeType) {
        this.directory = directory;
        this.extension = extension;
        this.mimeType = mimeType;
    }

    File createPath(File root) {
        return new File(new File(root, directory), displayName());
    }

    private String displayName() {
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        return "MagicDesk_" + stamp + extension;
    }

    interface PngWriter {
        void write(OutputStream output) throws IOException;
    }

    static void saveScreenshot(ContentResolver resolver, PngWriter writer) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, SCREENSHOT.displayName());
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, SCREENSHOT.directory);
        values.put(MediaStore.MediaColumns.MIME_TYPE, SCREENSHOT.mimeType);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri row = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
        if (row == null) throw new IOException("could not create screenshot in gallery");
        try {
            try (OutputStream output = resolver.openOutputStream(row)) {
                if (output == null) throw new IOException("could not open screenshot in gallery");
                writer.write(output);
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(row, values, null, null) != 1)
                throw new IOException("could not publish screenshot in gallery");
        } catch (IOException | RuntimeException error) {
            try {
                resolver.delete(row, null, null);
            } catch (RuntimeException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    String requirePath(File root, String path) {
        if (path == null) throw new IllegalArgumentException("missing capture output path");
        File file = new File(path);
        File expected = new File(root, directory);
        try {
            if (!file.getName().endsWith(extension) || !expected.equals(file.getParentFile())
                    || !file.equals(file.getCanonicalFile())) {
                throw new IllegalArgumentException("capture output must be a " + extension
                        + " file directly under " + expected);
            }
        } catch (IOException error) {
            throw new IllegalArgumentException("cannot resolve capture output", error);
        }
        return file.getPath();
    }

    void notifyGallery(Context client, String path) {
        try {
            MediaScannerConnection.scanFile(client, new String[]{path}, new String[]{mimeType}, null);
        } catch (RuntimeException error) {
            Log.w("MagicDeskCapture", "Capture saved but gallery scan unavailable: " + path, error);
        }
    }
}
