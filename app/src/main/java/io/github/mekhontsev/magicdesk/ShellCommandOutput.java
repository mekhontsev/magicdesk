package io.github.mekhontsev.magicdesk;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Binary pipe framing and per-command boundaries, independent of terminal rendering. */
final class ShellCommandOutput {
    static final int STDOUT = 33;
    static final int STDERR = 34;
    static final int MAX_FRAME = 8192;
    private static final int MAX_COMPLETION = 16 * 1024;

    // A newline can be a readiness signal. Never retain it waiting for the next frame.
    static String delimiter(String marker) { return "\036" + marker; }

    interface Sink {
        void write(byte[] bytes, int offset, int length) throws IOException;
        default void stderr(byte[] bytes, int offset, int length) throws IOException { }
    }

    record Result(int exitCode, String workingDirectory, String output,
            String stderr, boolean stderrTruncated) { }

    static final class Failure extends IOException {
        final String stderr;
        final boolean stderrTruncated;
        Failure(IOException cause, DiagnosticCapture diagnostics) {
            super(cause.getMessage(), cause);
            stderr = diagnostics.text();
            stderrTruncated = diagnostics.truncated();
        }
    }

    static byte[] readFrame(DataInputStream input, int kind) throws IOException {
        final int length = input.readInt();
        if ((kind != STDOUT && kind != STDERR) || length < 1 || length > MAX_FRAME)
            throw new IOException("invalid shell output frame");
        final byte[] bytes = new byte[length];
        input.readFully(bytes);
        return bytes;
    }

    static Result read(InputStream source, String marker, Sink destination) throws IOException {
        final var combined = new DiagnosticCapture(BoundedProcessRunner.DEFAULT_MAX_OUTPUT_BYTES);
        final var diagnostic = new DiagnosticCapture(BoundedProcessRunner.DEFAULT_MAX_OUTPUT_BYTES);
        final byte[] delimiter = delimiter(marker).getBytes(StandardCharsets.UTF_8);
        final Channel stdout = new Channel(delimiter, destination == null ? combined::write : destination);
        final Channel stderr = new Channel(delimiter, (bytes, offset, count) -> {
            diagnostic.write(bytes, offset, count);
            if (destination == null) combined.write(bytes, offset, count);
            else destination.stderr(bytes, offset, count);
        });
        final DataInputStream input = new DataInputStream(source);
        try {
            while (stdout.completion == null || stderr.completion == null) {
                final int kind = input.readUnsignedByte();
                (kind == STDOUT ? stdout : stderr).accept(readFrame(input, kind));
            }
            if (!stdout.completion.equals(stderr.completion)) {
                throw new IOException("shell output boundaries disagree");
            }
            return new Result(stdout.completion.exitCode, stdout.completion.directory,
                    combined.text(), diagnostic.text(), diagnostic.truncated());
        } catch (IOException error) { throw new Failure(error, diagnostic); }
    }

    private record Completion(int exitCode, String directory) { }

    /** Retains only a possible marker, never decodes user stdout as text. */
    private static final class Channel {
        final byte[] delimiter;
        final Sink sink;
        final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        ByteArrayOutputStream line;
        int matched;
        Completion completion;

        Channel(byte[] delimiter, Sink sink) {
            this.delimiter = delimiter;
            this.sink = sink;
        }

        void accept(byte[] bytes) throws IOException {
            int offset = 0;
            if (matched == 0 && line == null && completion == null) {
                while (offset < bytes.length && bytes[offset] != delimiter[0]) offset++;
                if (offset == bytes.length) {
                    sink.write(bytes, 0, offset);
                    return;
                }
                pending.write(bytes, 0, offset);
            }
            for (; offset < bytes.length; ++offset) consume(bytes[offset] & 255);
            flush();
        }

        void consume(int value) throws IOException {
            if (completion != null) throw new IOException("output after command boundary");
            if (value == (delimiter[matched] & 255)) {
                if (++matched == delimiter.length) {
                    matched = 0;
                    if (line != null) {
                        // An incomplete lookalike directly before the real boundary is user data.
                        pending.write(delimiter, 0, delimiter.length);
                        line.writeTo(pending);
                    }
                    line = new ByteArrayOutputStream();
                }
                return;
            }
            if (matched > 0) {
                if (line != null && line.size() > MAX_COMPLETION - matched)
                    throw new IOException("shell completion too long");
                (line == null ? pending : line).write(delimiter, 0, matched);
                matched = 0;
                consume(value);
                return;
            }
            if (line != null) {
                if (value != '\n') {
                    if (line.size() >= MAX_COMPLETION) throw new IOException("shell completion too long");
                    line.write(value);
                    return;
                }
                final byte[] candidate = line.toByteArray();
                line = null;
                final String text = new String(candidate, StandardCharsets.UTF_8);
                final int tab = text.indexOf('\t');
                if (tab > 0 && tab + 1 < text.length()) {
                    try {
                        completion = new Completion(Integer.parseInt(text.substring(0, tab)),
                                DesktopExecWorkingDirectory.normalize(text.substring(tab + 1)));
                        flush();
                        return;
                    } catch (IllegalArgumentException ignored) {
                        // A similar line produced by the command is ordinary output.
                    }
                }
                pending.write(delimiter, 0, delimiter.length);
                pending.write(candidate, 0, candidate.length);
            }
            pending.write(value);
        }

        void flush() throws IOException {
            if (pending.size() == 0) return;
            final byte[] bytes = pending.toByteArray();
            pending.reset();
            sink.write(bytes, 0, bytes.length);
        }
    }
}
