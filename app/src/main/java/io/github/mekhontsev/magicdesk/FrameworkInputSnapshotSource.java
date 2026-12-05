package io.github.mekhontsev.magicdesk;

import java.io.IOException;

/** Single acquisition boundary for bounded Android input-state snapshots. */
final class FrameworkInputSnapshotSource {
    private static final String DUMPSYS = "/system/bin/dumpsys";
    private static final long TIMEOUT_MILLIS = 3_000L;
    private static final int OUTPUT_LIMIT_BYTES = 1024 * 1024;

    private FrameworkInputSnapshotSource() {
    }

    static String readLocal() throws IOException, InterruptedException {
        return capture().text();
    }

    static BinderPayload capture() throws IOException, InterruptedException {
        return collect(new ProcessBuilder(DUMPSYS, "input").redirectErrorStream(true).start());
    }

    static BinderPayload collect(Process process) throws IOException, InterruptedException {
        final BoundedProcessRunner.BinaryResult result = BoundedProcessRunner.runBinary(
                process, TIMEOUT_MILLIS, OUTPUT_LIMIT_BYTES, 0);
        if (result.exitCode != 0) {
            throw new IOException(
                    "dumpsys input failed with exit code " + result.exitCode);
        }
        if (result.stdoutTruncated) {
            throw new IOException("dumpsys input output was truncated");
        }
        return new BinderPayload(result.stdout);
    }

    static String readRemote() throws IOException {
        return ShellAccess.readInputSnapshot();
    }
}
