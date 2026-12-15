package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.pm.PackageManager;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** APK packaging and authentication of separately installed launchers. */
final class LauncherExports {
    static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> new Thread(r, "MagicDeskLaunchers"));

    record Prepared(LauncherExportStore.Entry entry, GeneratedContentProvider.Export apk,
                    GeneratedContentProvider.Export archive) {
        void discardAsync() {
            IO.execute(() -> { discard(archive); discard(apk); });
        }

        private static void discard(GeneratedContentProvider.Export content) {
            if (content != null) try { content.discard(); }
            catch (IOException | RuntimeException error) {
                android.util.Log.w("MagicDesk", "Cannot discard unclaimed launcher export", error);
            }
        }
    }

    static LauncherExportStore store(Context context) {
        return new LauncherExportStore(context.getFilesDir().toPath().resolve("launcher-exports"));
    }

    static LauncherExportStore.Entry authenticate(Context context, String caller) throws IOException {
        var entry = store(context).get(LauncherExportStore.callerId(context.getPackageName(), caller));
        if (!signedByUs(context, entry)) throw new SecurityException("Launcher signature is not authorized");
        return entry;
    }

    static boolean signedByUs(Context context, LauncherExportStore.Entry entry) {
        return context.getPackageManager().hasSigningCertificate(entry.packageName(context.getPackageName()),
                java.util.HexFormat.of().parseHex(entry.certificate()), PackageManager.CERT_INPUT_SHA256);
    }

    static boolean installed(Context context, LauncherExportStore.Entry entry) {
        try {
            context.getPackageManager().getPackageInfo(entry.packageName(context.getPackageName()), PackageManager.PackageInfoFlags.of(0));
            return true;
        } catch (PackageManager.NameNotFoundException error) { return false; }
    }
    private LauncherExports() { }
}
