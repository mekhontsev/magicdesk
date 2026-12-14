package io.github.mekhontsev.magicdesk.documents;

import io.github.mekhontsev.magicdesk.ExecutorSocketEndpoint;
import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Only the owning APK knows how to start a bare Shroot command under this identity. */
public record LinuxFileExecutor(int uid, String store, String libraries, ExecutorSocketEndpoint.Factory endpoints,
                                Launcher launcher) {
    public interface Launcher {
        Closeable start(List<String> arguments, Runnable exited) throws IOException;
    }

    // A standalone exec deliberately receives none of the user's Android folder bindings.
    List<String> arguments(LinuxShare share, String socket, String token) {
        var args = new ArrayList<>(List.of("exec", store, "--cwd", "/"));
        if (!share.user().isEmpty()) args.addAll(List.of("--user", share.user()));
        args.addAll(List.of("--bind-ro-create", libraries, "/tmp/magicdesk-helpers",
                "--env", "MAGICDESK_GUEST_FILES_SOCKET=" + socket,
                "--env", "MAGICDESK_GUEST_FILES_TOKEN=" + token,
                "--", "/tmp/magicdesk-helpers/libmagicdesk_guest_files.so",
                "--documents", share.writable() ? "rw" : "ro", share.directory()));
        return args;
    }
}
