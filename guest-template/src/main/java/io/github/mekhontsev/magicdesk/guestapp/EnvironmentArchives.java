package io.github.mekhontsev.magicdesk.guestapp;

import io.github.mekhontsev.magicdesk.ByteStreams;
import io.github.mekhontsev.magicdesk.CapsuleType;
import io.github.mekhontsev.magicdesk.OperationResources;
import io.github.mekhontsev.magicdesk.RuntimeDataPaths;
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

    private static ProcessBuilder worker(CapsuleType type,Command factory,String verb,Path from,Path to) throws IOException {
        return type==CapsuleType.NATIVE ? factory.create(verb,"--host",from.toString(),to.toString())
                : factory.create(verb,from.toString(),to.toString());
    }

    static void restore(Path cache,Path store,Source source,Command command,OperationResources resources) throws Exception {
        if (Files.exists(store,java.nio.file.LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Linux environment already exists");
        transfer(CapsuleType.LINUX,cache,store,source,null,command,resources);
    }
    static void backup(Path cache,Path store,Destination destination,Command command,OperationResources resources) throws Exception {
        transfer(CapsuleType.LINUX,cache,store,null,destination,command,resources);
    }
    interface Output { Destination document(String name); }
    interface Input { Source document(String name) throws IOException; }

    static void exportCapsule(Path cache,RuntimeDataPaths paths,Path installedApk,CapsuleManifest manifest,
            Output output,Command command,OperationResources resources) throws Exception {
        copy(() -> Files.newInputStream(installedApk),output.document(CapsuleManifest.APK),resources);
        if (manifest.type()==CapsuleType.NATIVE) {
            validateNative(paths.nativeRoot());
            transfer(CapsuleType.NATIVE,cache,paths.nativeRoot(),null,output.document(CapsuleManifest.NATIVE),command,resources);
        } else backup(cache,paths.linux(),output.document(CapsuleManifest.LINUX),command,resources);
        // The manifest is the last document. A failed export is not an import candidate.
        byte[] json=manifest.encode();
        copy(() -> new java.io.ByteArrayInputStream(json),output.document(CapsuleManifest.FILE),resources);
    }

    private static void validateNative(Path root) throws IOException {
        for (Path path:java.util.List.of(root,root.resolve("home"),root.resolve("usr"))) {
            if (!Files.isDirectory(path,java.nio.file.LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Invalid native directory: "+path);
        }
        try (var children=Files.newDirectoryStream(root)) {
            for (Path child:children) if (!java.util.Set.of("home","usr").contains(child.getFileName().toString()))
                throw new IOException("Unexpected native directory entry: "+child);
        }
    }

    static CapsuleManifest restoreCapsule(Path cache,RuntimeDataPaths paths,String packageName,CapsuleType type,Input input,
            Command command,OperationResources resources) throws Exception {
        requireActive(resources);
        CapsuleManifest manifest;
        try (var stream=input.document(CapsuleManifest.FILE).open()) {
            if (stream==null) throw new IOException("Missing capsule manifest");
            manifest=CapsuleManifest.parse(ByteStreams.readUpTo(stream,CapsuleManifest.LIMIT+1),packageName,type);
        }
        if (type==CapsuleType.LINUX)
            restore(cache,paths.linux(),input.document(CapsuleManifest.LINUX),command,resources);
        else {
            if (Files.exists(paths.nativeRoot(),java.nio.file.LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Native environment already exists");
            transfer(type,cache,paths.nativeRoot(),input.document(CapsuleManifest.NATIVE),null,command,resources);
        }
        return manifest;
    }

    private static void transfer(CapsuleType storage,Path cache,Path store,Source source,Destination destination,
            Command command,OperationResources resources) throws Exception {
        requireActive(resources);
        Path directory=Files.createTempDirectory(cache,"capsule-archive-");
        Path archive=directory.resolve("backup.tar.zst"), log=directory.resolve("native.log");
        try (java.io.Closeable stage=() -> removeStage(directory)) {
            if (source!=null) copy(source,() -> Files.newOutputStream(archive),resources);
            requireActive(resources);
            // Hold exclusive Linux access only for the store operation, never for a provider stream.
            try (var access=storage==CapsuleType.LINUX ? LinuxFileAccess.exclusive(FolderMounts.INDEPENDENT) : null) {
                if (source==null) run(worker(storage,command,"backup",store,archive),log,resources);
                else if (storage==CapsuleType.LINUX) {
                    // Shroot publishes and rebases the Linux store at its final path.
                    run(worker(storage,command,"restore",archive,store),log,resources);
                } else {
                    Path incoming=directory.resolve("native");
                    run(worker(storage,command,"restore",archive,incoming),log,resources);
                    validateNative(incoming);
                    requireActive(resources);
                    Files.move(incoming,store);
                }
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
