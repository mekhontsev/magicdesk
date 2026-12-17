package io.github.mekhontsev.magicdesk.documents;

import android.content.Context;
import android.os.Environment;
import android.os.storage.StorageManager;
import io.github.mekhontsev.magicdesk.connections.R;
import java.io.File;
import java.io.IOException;
import java.util.List;

/** A native mount for one Linux environment, independent of document tree grants. */
public enum PhoneStorage {
    OFF(null), READ_ONLY("--bind-ro-create"), READ_WRITE("--bind-create");

    @android.annotation.SuppressLint("SdCardPath") // Linux target only. StorageManager supplies the Android source.
    public static final String TARGET = "/sdcard";
    public final String option;

    PhoneStorage(String option) { this.option = option; }

    public interface Settings {
        boolean needsAppGrant();
        default boolean missingGrant(PhoneStorage mode) {
            return mode != OFF && needsAppGrant() && !granted();
        }
        PhoneStorage phoneStorage() throws IOException;
        void phoneStorage(PhoneStorage mode) throws IOException;
    }

    public static Settings capsule(Context context) {
        var prefs = context.getSharedPreferences("linux-storage", Context.MODE_PRIVATE);
        return new Settings() {
            public boolean needsAppGrant() { return true; }
            public PhoneStorage phoneStorage() { return valueOf(prefs.getString("mode", OFF.name())); }
            public void phoneStorage(PhoneStorage mode) throws IOException {
                if (!prefs.edit().putString("mode", mode.name()).commit())
                    throw new IOException("Cannot save phone storage settings");
            }
        };
    }

    static boolean granted() {
        try { return Environment.isExternalStorageManager(); }
        catch (SecurityException unavailable) { return false; }
    }

    /** Query the owning package at launch, not when its console was opened. */
    public static File primary(Context context, boolean appExecutor) throws IOException {
        if (appExecutor && !granted()) throw new IOException(context.getString(R.string.folder_storage_denied));
        var storage = context.getSystemService(StorageManager.class);
        File directory = storage == null ? null : storage.getPrimaryStorageVolume().getDirectory();
        if (directory == null || !directory.isAbsolute())
            throw new IOException("Phone storage unavailable. Check /sdcard in Shared folders.");
        return directory;
    }

    public List<String> arguments(Context context) throws IOException {
        if (this == OFF) return List.of();
        File directory = primary(context, true);
        if (!directory.isDirectory() || !directory.canRead() || !directory.canExecute())
            throw new IOException("Phone storage unavailable. Check /sdcard in Shared folders.");
        if (this == READ_WRITE && !directory.canWrite())
            throw new IOException("Phone storage is not writable. Check /sdcard in Shared folders.");
        return List.of(option, directory.getPath(), TARGET);
    }
}
