package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Runs one-shot host commands. The test chooses whether stderr is merged into stdout. */
public final class FixtureCommand {
    private FixtureCommand() {}

    static final String PRINT_ARGUMENTS = "for arg in \"$@\"; do printf '%s\\0' \"$arg\"; done";

    static java.util.List<String> arguments(String data) {
        if (data.isEmpty()) return java.util.List.of();
        if (!data.endsWith("\0")) throw new AssertionError("Incomplete shell argument capture");
        return java.util.List.of(data.substring(0, data.length() - 1).split("\0", -1));
    }

    public static BoundedProcessRunner.BinaryResult run(ProcessBuilder command, long timeoutMillis)
            throws IOException, InterruptedException {
        var result = BoundedProcessRunner.runBinary(command.start(), timeoutMillis, 512 * 1024, 64 * 1024);
        if (result.stdoutTruncated || result.stderrTruncated)
            throw new AssertionError("Truncated output from " + command.command().get(0));
        return result;
    }

    public static String output(ProcessBuilder command, int expectedCode, long timeoutMillis)
            throws IOException, InterruptedException {
        var result = run(command, timeoutMillis);
        String text = new String(result.stdout, StandardCharsets.UTF_8);
        assertEquals(text + result.stderr, expectedCode, result.exitCode);
        return text;
    }
}
