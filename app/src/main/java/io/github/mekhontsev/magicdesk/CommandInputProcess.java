package io.github.mekhontsev.magicdesk;

import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;

/** The caller owns stdin: closing the channel interrupts a full pipe without killing its reader. */
record CommandInputProcess(Process process, FileChannel input) {
    static CommandInputProcess start(ProcessBuilder builder) throws IOException {
        var pipe = ParcelFileDescriptor.createPipe();
        var output = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]);
        Process child = null;
        try {
            try (var read = pipe[0]) {
                child = builder.redirectInput(new File("/proc/self/fd/" + read.getFd())).start();
            }
            return new CommandInputProcess(child, output.getChannel());
        } catch (IOException | RuntimeException error) {
            try { output.close(); } catch (IOException cleanup) { error.addSuppressed(cleanup); }
            if (child != null) child.destroyForcibly();
            throw error;
        }
    }

    OutputStream writer() { return Channels.newOutputStream(input); }
}
