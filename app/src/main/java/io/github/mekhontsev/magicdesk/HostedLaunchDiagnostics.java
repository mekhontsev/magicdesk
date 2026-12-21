package io.github.mekhontsev.magicdesk;

import java.time.Instant;
import java.util.regex.Pattern;

/** Only the initial client's stderr, until its first window is admitted or the launch ends. */
final class HostedLaunchDiagnostics implements ShellCommandOutput.Sink {
    private static final int LIMIT = 8192;
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)authorization|bearer\\s|cookie|password|passwd|secret|token|private key|api[_-]?key|://[^\\s/]*@");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");
    private record Failure(Instant time, GraphicalProtocol protocol, String reason, DiagnosticCapture capture) { }
    private static volatile Failure last;
    private DiagnosticCapture capture = new DiagnosticCapture(LIMIT);
    private Integer exitCode;

    @Override public void write(byte[] bytes, int offset, int length) { /* stdout is application data */ }

    @Override public synchronized void stderr(byte[] bytes, int offset, int length) {
        if (capture != null) capture.write(bytes, offset, length);
    }

    synchronized void discard() { capture = null; }

    synchronized void exited(int code) { exitCode = code; }

    synchronized void failed(GraphicalProtocol protocol, String reason) {
        if (capture == null) return;
        // Transfer ownership before cancelling the process. Decode only on explicit report collection.
        if (exitCode != null) reason += " | exit=" + exitCode;
        last = new Failure(Instant.now(), protocol, reason, capture);
        capture = null;
    }

    static void clear() { last = null; }

    static void appendLocalReport(StringBuilder report) {
        var failure = last;
        if (failure == null) return;
        report.append("## Last failed Linux window launch\n\n")
                .append(failure.time).append(" | ").append(failure.protocol.wireName)
                .append(" | ").append(failure.reason).append("\n\n")
                .append("Application stderr may contain private data. Review before sharing.\n\n");
        var text = failure.capture.lines();
        if (text.isBlank()) report.append("    (no stderr received)\n");
        else for (String line : text.split("\n")) {
            String clean = CONTROL.matcher(line).replaceAll(" ");
            report.append("    ").append(PRIVATE.matcher(clean).find() ? "[redacted]" : clean).append('\n');
        }
        report.append('\n');
    }
}
