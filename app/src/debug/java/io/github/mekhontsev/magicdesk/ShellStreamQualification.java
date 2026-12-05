package io.github.mekhontsev.magicdesk;

import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.*;

/** app_process, ordinary app UID, with a scratch data directory and unpacked APK native directory. */
final class ShellStreamQualification {
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || Process.myUid() < 10000) throw new IllegalArgumentException("Use app UID and scratch dirs");
        android.os.Looper.prepareMainLooper();
        var data = new File(args[0]);
        var context = new ContextWrapper(null) {
            @Override public File getDataDir() { return data; }
            @Override public ApplicationInfo getApplicationInfo() {
                var info = new ApplicationInfo(); info.nativeLibraryDir = args[1]; return info;
            }
            @Override public String getPackageName() { return "io.github.mekhontsev.magicdesk"; }
        };
        var service = new ShellCommandService(context);
        var directory = Files.createTempDirectory(data.toPath(), "stdin-");
        var fifo = directory.resolve("release");
        try {
            Os.mkfifo(fifo.toString(), 0600);
            var gate = Os.open(fifo.toString(), OsConstants.O_RDWR | OsConstants.O_CLOEXEC, 0);
            try {
                var pool = Executors.newFixedThreadPool(2);
                try (var reader = new ParcelFileDescriptor.AutoCloseInputStream(service.openOwnedStream(
                        "dd bs=1 count=1 of=/dev/null 2>/dev/null; printf R; IFS= read -r line < "
                        + ShellCommandLine.quote(fifo.toString()), 11, new Binder()))) {
                    var writer = pool.submit(() -> {
                        try { service.writeStream(11, "a".repeat(262144)); return false; }
                        catch (IllegalStateException closed) { return true; }
                    });
                    var first = pool.submit((Callable<Integer>)reader::read);
                    // EVENT_WAIT: child consumed one byte and retains stdin; timeout fails the setup.
                    if (first.get(4, TimeUnit.SECONDS) != 'R' || writer.isDone()) throw new AssertionError("stdin not full");
                    var close = pool.submit(() -> service.closeStream(11));
                    // EVENT_WAIT: session cancellation must finish independently of opening the fixture's gate.
                    close.get(4, TimeUnit.SECONDS);
                    if (!writer.get(2, TimeUnit.SECONDS)) throw new AssertionError("closed write succeeded");
                } finally {
                    Os.write(gate, new byte[]{10}, 0, 1);
                    service.closeStream(11);
                    pool.shutdownNow();
                }
            } finally { Os.close(gate); }
        } finally { Files.deleteIfExists(fifo); Files.delete(directory); }
        System.out.println("PASS Shell stream cancellation under stdin backpressure");
    }
}
