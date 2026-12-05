package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** A native guest command must return one complete, bounded reply. */
final class GuestCommandReply {
    static final int JSON_LIMIT = 8 * 1024 * 1024;

    static String text(BoundedProcessRunner.BinaryResult result, String operation) throws IOException {
        if (result.exitCode != 0)
            throw new IOException("Guest image " + operation + " failed (exit " + result.exitCode + ")");
        if (result.stdoutTruncated) throw new IOException("Guest reply exceeds size limit");
        return new String(result.stdout, StandardCharsets.UTF_8);
    }

    private GuestCommandReply() { }
}
