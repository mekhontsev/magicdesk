package io.github.mekhontsev.magicdesk.guestapp;

import io.github.mekhontsev.magicdesk.CapsuleType;
import io.github.mekhontsev.magicdesk.GuestNetworkProfile;
import io.github.mekhontsev.magicdesk.GuestSessionOptions;
import io.github.mekhontsev.magicdesk.NativePtyProcess;
import io.github.mekhontsev.magicdesk.NativeShell;
import io.github.mekhontsev.magicdesk.OperationResources;
import io.github.mekhontsev.magicdesk.RuntimeDataPaths;
import io.github.mekhontsev.magicdesk.documents.LocalLinuxCommand;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Exercise the packaged shell, PTY and both archive workers without installing a second APK. */
public final class NativeCapsuleProbe {
    public static void main(String[] args) {
        try {
            exercise(Path.of(args[0]));
        } catch (Throwable failure) {
            // app_process otherwise reports assertions only to the Android crash log.
            failure.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void exercise(Path scratch) throws Exception {
        for (var type:java.util.List.of(CapsuleType.LINUX,CapsuleType.NATIVE)) {
            Path dir=Files.createDirectory(scratch.resolve(type.name()));
            Path cache=Files.createDirectory(dir.resolve("cache")), backup=Files.createDirectory(dir.resolve("transfer"));
            var source=new RuntimeDataPaths(Files.createDirectory(dir.resolve("source")));
            var target=new RuntimeDataPaths(Files.createDirectory(dir.resolve("destination")));
            boolean host=type==CapsuleType.NATIVE;
            Path lib=scratch.resolve("lib");
            if (host) {
                // The disposable fixture has finished its Linux checks. Only ship Native's own workers.
                var required=java.util.Set.of("libshroot_cli.so","libshroot_guest_bootstrap.so",
                        "libshroot_guest_supervisor.so","libshroot_guest_image.so","libmagicdesk_mksh.so",
                        "libmagicdesk_pty_bridge.so","libmagicdesk_curl.so","libmagicdesk_ssh.so");
                try (var files=Files.newDirectoryStream(lib)) {
                    for (Path f:files) if (!required.contains(f.getFileName().toString())) Files.delete(f);
                }
            }
            String libraries=lib.toString();
            var tool=new LocalLinuxCommand(libraries,dir.toFile(),dir.resolve("tmp"));
            try (var resources=new OperationResources()) {
                CapsuleManifest metadata;
                if (host) {
                    terminal(source,libraries,false);
                    Files.write(source.home().resolve("keep"),new byte[]{3,5});
                    Files.createSymbolicLink(source.prefix().resolve("link"),Path.of("../home/keep"));
                    terminal(source,libraries,true);
                    metadata=new CapsuleManifest.Native("probe",true);
                } else {
                    EnvironmentArchives.restore(cache,source.linux(),() -> Files.newInputStream(scratch.resolve("named.tar.zst")),
                            tool::command,resources);
                    metadata=new CapsuleManifest.Linux("probe",CapsuleLaunch.TERMINAL,
                            GuestSessionOptions.DIRECT,GuestNetworkProfile.Mode.NONE);
                }
                EnvironmentArchives.exportCapsule(cache,source,scratch.resolve("guest-template.apk"),metadata,
                        name -> () -> Files.newOutputStream(backup.resolve(name)),tool::command,resources);
                var restored=EnvironmentArchives.restoreCapsule(cache,target,"probe",type,
                        name -> () -> Files.newInputStream(backup.resolve(name)),tool::command,resources);
                if (!metadata.equals(restored) || Files.exists(target.root().resolve("files"))
                        || Files.exists(target.root().resolve("cache")) || Files.exists(host ? target.linux() : target.nativeRoot()))
                    throw new AssertionError("Incomplete or excessive capsule restore");
                if (host) {
                    if (!Files.isSymbolicLink(target.prefix().resolve("link"))
                            || !java.util.Arrays.equals(new byte[]{3,5},Files.readAllBytes(target.prefix().resolve("link"))))
                        throw new AssertionError("Native data missing");
                    terminal(target,libraries,true);
                } else {
                    EnvironmentArchives.backup(cache,target.linux(),() -> Files.newOutputStream(dir.resolve("again.tar.zst")),
                            tool::command,resources);
                }
            }
        }
        System.out.println("PASS capsule PTY, Native and Full, separate transfers and standalone Linux export");
    }

    private static void terminal(RuntimeDataPaths paths,String libraries,boolean full) throws Exception {
        var command=NativeShell.capsule(paths,libraries,30,96,full);
        String script="test \"$PWD\" = \"$HOME\" && test \"$PREFIX\" = \"$MAGICDESK_ROOT/native/usr\""
                +" && test \"$MAGICDESK_HOST\" = "+(full ? "full" : "native")
                +" && test -z \"$MAGICDESK_COMMAND_APK\" && curl --version && command -v ssh"
                +" && ! command -v shroot && test -z \"$SHROOT_LIBRARY\" && ./tool"
                +" && printf '%s%s\\n' CAPSULE_ OK\nexit\n";
        Path tool=paths.home().resolve("tool");
        if (!full) {
            Files.write(tool,"#!/system/bin/sh\nexit 0\n".getBytes(StandardCharsets.UTF_8));
            if (!tool.toFile().setExecutable(true,true)) throw new AssertionError("chmod");
        }
        try (var pty=new NativePtyProcess(command)) {
            pty.write(script.getBytes(StandardCharsets.UTF_8));
            var bytes=new java.io.ByteArrayOutputStream();
            byte[] buffer=new byte[4096]; int n;
            while ((n=pty.inputStream().read(buffer))>=0) bytes.write(buffer,0,n);
            String output=new String(bytes.toByteArray(),StandardCharsets.UTF_8);
            if (!output.contains("CAPSULE_OK")) throw new AssertionError(output);
        }
    }
}
