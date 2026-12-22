package io.github.mekhontsev.magicdesk;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Bounded command diagnostics, preserving both startup and the final error. */
final class DiagnosticCapture {
    private ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private byte[] retained;
    private int tail;
    private final int limit;

    DiagnosticCapture(int limit) {
        if (limit < 1) throw new IllegalArgumentException("empty capture");
        this.limit = limit;
    }

    boolean truncated() { return retained != null; }

    void write(byte[] input, int offset, int length) {
        if (length == 0) return;
        if (retained == null) {
            final int accepted = Math.min(length, limit - bytes.size());
            bytes.write(input, offset, accepted);
            offset += accepted;
            length -= accepted;
            if (length == 0) return;
            retained = bytes.toByteArray();
            bytes = null;
            tail = retained.length / 2;
        }
        // Keep the startup prefix and a ring containing the most recent diagnostics.
        final int start = retained.length / 2;
        final int capacity = retained.length - start;
        if (length >= capacity) {
            System.arraycopy(input, offset + length - capacity, retained, start, capacity);
            tail = start;
            return;
        }
        final int first = Math.min(length, retained.length - tail);
        System.arraycopy(input, offset, retained, tail, first);
        System.arraycopy(input, offset + first, retained, start, length - first);
        tail = start + (tail - start + length) % capacity;
    }

    String text() { return text(false); }

    // Line filters cannot interpret a fragment without its prefix (e.g. a credential name).
    String lines() { return text(true); }

    private String text(boolean wholeLines) {
        if (retained == null) return ByteStreams.utf8(bytes);
        final int start = retained.length / 2;
        final byte[] ordered = new byte[retained.length - start];
        final int first = retained.length - tail;
        System.arraycopy(retained, tail, ordered, 0, first);
        System.arraycopy(retained, start, ordered, first, tail - start);
        int headEnd = start, tailStart = 0;
        if (wholeLines) {
            while (headEnd > 0 && retained[headEnd - 1] != '\n') headEnd--;
            while (tailStart < ordered.length && ordered[tailStart++] != '\n') { }
        }
        return new String(retained, 0, headEnd, StandardCharsets.UTF_8)
                + "\n[MagicDesk: command output truncated]\n"
                + new String(ordered, tailStart, ordered.length - tailStart, StandardCharsets.UTF_8);
    }
}
