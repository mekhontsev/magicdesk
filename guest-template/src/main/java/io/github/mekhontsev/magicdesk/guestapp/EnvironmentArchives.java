package io.github.mekhontsev.magicdesk.guestapp;

import io.github.mekhontsev.magicdesk.ByteStreams;
import io.github.mekhontsev.magicdesk.OperationResources;
import io.github.mekhontsev.magicdesk.documents.FolderMounts;
import io.github.mekhontsev.magicdesk.documents.LinuxFileAccess;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Owns archive staging and cancellation; native Shroot owns the storage format. */
final class EnvironmentArchives {
    interface Source { InputStream open() throws IOException; }
    interface Destination { OutputStream open() throws IOException; }
    interface Command { ProcessBuilder create(String... arguments) throws IOException; }

    static void restore(Path cache,Path store,Source source,Command command,OperationResources resources) throws Exception {
        transfer(cache,store,source,null,command,resources);
    }
    static void backup(Path cache,Path store,Destination destination,Command command,OperationResources resources) throws Exception {
        transfer(cache,store,null,destination,command,resources);
    }
    static void exportCapsule(Path cache,Path store,Path installedApk,Destination backup,Destination apk,
            Command command,OperationResources resources) throws Exception {
        backup(cache,store,backup,command,resources);
        copy(() -> Files.newInputStream(installedApk),apk,resources);
    }
    private static void transfer(Path cache,Path store,Source source,Destination destination,
            Command command,OperationResources resources) throws Exception {
        requireActive(resources);
        Path directory=Files.createTempDirectory(cache,"linux-archive-");
        Path archive=directory.resolve("backup.tar.zst"), log=directory.resolve("native.log");
        try (java.io.Closeable stage=() -> removeStage(directory)) {
            if (source!=null) copy(source,() -> Files.newOutputStream(archive),resources);
            requireActive(resources);
            if (source!=null) {
                run(command.create("restore",archive.toString(),store.toString()),log,resources);
            } else try (var access=LinuxFileAccess.exclusive(FolderMounts.INDEPENDENT)) {
                run(command.create("backup",store.toString(),archive.toString()),log,resources);
            }
            if (destination!=null) copy(() -> Files.newInputStream(archive),destination,resources);
        }
    }
    private static void copy(Source source,Destination destination,OperationResources resources) throws IOException {
        try (var reader=resources.reserve(); var writer=resources.reserve()) {
            requireActive(resources);
            try (InputStream input=source.open()) {
                if (input==null) throw new IOException("Archive is unavailable");
                reader.attach(input);
                requireActive(resources);
                try (OutputStream output=destination.open()) {
                    if (output==null) throw new IOException("Archive destination is unavailable");
                    writer.attach(output);
                    byte[] buffer=new byte[131072]; int count;
                    while ((count=input.read(buffer))>=0) {
                        requireActive(resources);
                        output.write(buffer,0,count);
                    }
                    requireActive(resources);
                    output.flush();
                }
            }
        }
    }
    private static void run(ProcessBuilder command,Path log,OperationResources resources) throws Exception {
        // Run on the existing archive worker. Cancellation interrupts its wait, not the UI thread.
        var nativeWork=new FutureTask<Void>(() -> { runNative(command,log,resources); return null; });
        try (var child=resources.reserve()) {
            child.attach(() -> nativeWork.cancel(true));
            nativeWork.run();
            // run() is synchronous; get() only unwraps its completed outcome.
            try { nativeWork.get(); }
            catch (CancellationException e) { throw new IOException("Archive operation cancelled",e); }
            catch (ExecutionException e) {
                if (e.getCause() instanceof Exception error) throw error;
                if (e.getCause() instanceof Error error) throw error;
                throw new IOException("Archive process failed",e.getCause());
            }
        }
    }
    private static void runNative(ProcessBuilder command,Path log,OperationResources resources) throws Exception {
        requireActive(resources);
        Process process=command.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            // EVENT_WAIT: native archive completion; deadline cancels this owned operation.
            if (!process.waitFor(1,TimeUnit.HOURS)) throw new IOException("Archive operation timed out");
            requireActive(resources);
            if (process.exitValue()!=0) {
                try (var input=Files.newInputStream(log)) {
                    throw new IOException(new String(ByteStreams.readUpTo(input, 8192),StandardCharsets.UTF_8));
                }
            }
        } finally {
            if (process.isAlive()) {
                process.destroy();
                try {
                    // EVENT_WAIT: native cancellation completes; timeout force-terminates this child.
                    if (!process.waitFor(5,TimeUnit.SECONDS)) process.destroyForcibly();
                } catch (InterruptedException error) { process.destroyForcibly(); Thread.currentThread().interrupt(); }
            }
        }
    }
    private static void requireActive(OperationResources resources) throws IOException {
        if (resources.isClosed()) throw new IOException("Archive operation cancelled");
    }
    private static void removeStage(Path directory) throws IOException {
        Files.walkFileTree(directory,new java.nio.file.SimpleFileVisitor<>() {
            @Override public java.nio.file.FileVisitResult visitFile(Path file,java.nio.file.attribute.BasicFileAttributes attributes) throws IOException {
                Files.delete(file); return java.nio.file.FileVisitResult.CONTINUE;
            }
            @Override public java.nio.file.FileVisitResult postVisitDirectory(Path path,IOException error) throws IOException {
                if (error!=null) throw error;
                Files.delete(path); return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }
    private EnvironmentArchives() { }
}
