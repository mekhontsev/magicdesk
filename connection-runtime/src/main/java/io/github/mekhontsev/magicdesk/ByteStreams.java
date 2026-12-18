package io.github.mekhontsev.magicdesk;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/** Bounded stream reads. Never consume a byte from the following message. */
public final class ByteStreams {
    private ByteStreams() { }

    public static String utf8(ByteArrayOutputStream bytes) {
        try { return bytes.toString(StandardCharsets.UTF_8.name()); }
        catch (UnsupportedEncodingException impossible) { throw new AssertionError(impossible); }
    }

    public static byte[] readUpTo(InputStream input, int limit) throws IOException {
        if (limit < 0) throw new IllegalArgumentException("Negative byte limit");
        byte[] bytes = new byte[Math.min(limit, 8192)];
        int used = 0;
        while (used < limit) {
            if (used == bytes.length) {
                int next = input.read();
                if (next < 0) break;
                bytes = Arrays.copyOf(bytes, used + Math.min(limit - used, used));
                bytes[used++] = (byte) next;
            }
            int count = readUpTo(input, bytes, used, bytes.length - used);
            used += count;
            if (used != bytes.length) break;
        }
        return used == bytes.length ? bytes : Arrays.copyOf(bytes, used);
    }

    public static int readUpTo(InputStream input, byte[] bytes, int offset, int length) throws IOException {
        Objects.checkFromIndexSize(offset, length, bytes.length);
        int used = 0;
        while (used < length) {
            int n = input.read(bytes, offset + used, length - used);
            if (n < 0) break;
            if (n == 0) throw new IOException("Stream read made no progress");
            used += n;
        }
        return used;
    }

    public static byte[] readAll(InputStream input) throws IOException {
        byte[] bytes = readUpTo(input, Integer.MAX_VALUE - 8);
        if (bytes.length == Integer.MAX_VALUE - 8 && input.read() != -1) throw new IOException("Stream too large");
        return bytes;
    }
}
