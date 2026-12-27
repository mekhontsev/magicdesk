package io.github.mekhontsev.magicdesk;

import java.time.Instant;
import java.util.regex.Pattern;

/** Only the initial client, until its first window is admitted or the launch ends. */
final class HostedLaunchDiagnostics implements ShellCommandOutput.Sink {
    private static final int LIMIT = 8192;
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)authorization|bearer\\s|cookie|password|passwd|secret|token|private key|api[_-]?key|://[^\\s/]*@");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");
    private record Failure(Instant time, GraphicalProtocol protocol, String reason, DiagnosticCapture capture) { }
    private static volatile Failure last;
    private DiagnosticCapture capture = new DiagnosticCapture(LIMIT);
    private DiagnosticCapture desktopOutput;
    private Integer exitCode;

    HostedLaunchDiagnostics(boolean desktop) {
        // Session launchers may print prerequisite errors to stdout. Application stdout is document data.
        if (desktop) desktopOutput = new DiagnosticCapture(2048);
    }

    @Override public synchronized void write(byte[] bytes, int offset, int length) {
        if (desktopOutput != null) desktopOutput.write(bytes, offset, length);
    }

    @Override public synchronized void stderr(byte[] bytes, int offset, int length) {
        if (capture != null) capture.write(bytes, offset, length);
    }

    synchronized void discard() { capture = desktopOutput = null; }

    synchronized void exited(int code) { exitCode = code; }

    // Kept separate from the session error, automation events and exported diagnostics.
    synchronized String localDetail() {
        if (capture == null || exitCode == null || exitCode == 0) return "";
        String output = desktopOutput == null ? "" : cleanLines(desktopOutput).strip();
        String errors = cleanLines(capture).strip();
        return output.isEmpty() ? errors : errors.isEmpty() ? output : output + "\n\n" + errors;
    }

    synchronized void failed(GraphicalProtocol protocol, String reason) {
        if (capture == null) return;
        // Transfer ownership before cancelling the process. Decode only on explicit report collection.
        if (exitCode != null) reason += " | exit=" + exitCode;
        last = new Failure(Instant.now(), protocol, reason, capture);
        discard();
    }

    static void clear() { last = null; }

    static void appendLocalReport(StringBuilder report) {
        var failure = last;
        if (failure == null) return;
        report.append("## Last failed Linux window launch\n\n")
                .append(failure.time).append(" | ").append(failure.protocol.wireName)
                .append(" | ").append(failure.reason).append("\n\n")
                .append("Application stderr may contain private data. Review before sharing.\n\n");
        var text = cleanLines(failure.capture);
        if (text.isBlank()) report.append("    (no stderr received)\n");
        else for (String line : text.split("\n")) report.append("    ").append(line).append('\n');
        report.append('\n');
    }

    private static String cleanLines(DiagnosticCapture data) {
        StringBuilder result = new StringBuilder();
        for (String line : data.lines().split("\n")) {
            String clean = CONTROL.matcher(line).replaceAll(" ");
            result.append(PRIVATE.matcher(clean).find() ? "[redacted]" : clean).append('\n');
        }
        return result.toString();
    }
}
