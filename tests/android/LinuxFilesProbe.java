package io.github.mekhontsev.magicdesk.documents;

import io.github.mekhontsev.magicdesk.LinuxStoreBridgeProbe;
import java.nio.file.Path;
import java.util.UUID;

/** Real APK helper and native store admission, without touching the installed library. */
public final class LinuxFilesProbe {
    public static void main(String[] args) throws Exception {
        Path scratch = Path.of(args[0]);
        Path store = Path.of(args[1]);
        String library = scratch.resolve("library one").toString();
        var command = new LocalLinuxCommand(scratch.resolve("lib").toString(), scratch.toFile(), scratch.resolve("tmp"));
        var files = command.files(store);
        try (var bridge = new LinuxStoreBridgeProbe(scratch);
             var session = new LinuxShareSession(new LinuxShare(UUID.randomUUID().toString(), bridge.scope(store),
                     "Test", "/projects", "0", false, 0))) {
            long inode = session.use(key -> files, null, tree -> {
                bridge.run(125, "shroot", "maintain", store.toString());
                return tree.metadata(LinuxTree.STAT, LinuxDocumentId.parse(session.share.id()), null).inode();
            });
            bridge.run(0, "shroot", "maintain", scratch.relativize(store).toString());
            if (inode != session.use(key -> files, null, tree -> tree.root.inode()))
                throw new AssertionError("Shared folder changed after maintenance");
            try (var access = LinuxFileAccess.exclusive(session.share.scope())) {
                int code = command.command("backup", store.toString(), scratch.resolve("test.tar.zst").toString())
                        .inheritIO().start().waitFor();
                if (code != 0) throw new AssertionError("Backup after idle file access: " + code);
            }
            if (inode != session.use(key -> files, null, tree -> tree.root.inode()))
                throw new AssertionError("Shared folder changed after backup");
            bridge.run(0, "magicdesk", "linux", "--library", library, "dns", "probe", "192.0.2.1", "--replace");
            session.use(key -> files, null, tree -> tree.root);
            bridge.run(1, "shroot", "--library", library, "backup", "probe", scratch.resolve("missing/out").toString());
            session.use(key -> files, null, tree -> tree.root);
            bridge.run(0, "shroot", "--library", library, "backup", "probe", scratch.resolve("named.tar.zst").toString());
            session.use(key -> files, null, tree -> tree.root);
            bridge.run(0, "shroot", "--library", library, "remove", "probe");
            if (java.nio.file.Files.exists(store)) throw new AssertionError("Named store not removed");
        }
        System.out.println("PASS active read, maintenance, DNS, failed and successful backup, reopen and removal");
    }
}
