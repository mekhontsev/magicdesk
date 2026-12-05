package io.github.mekhontsev.magicdesk;

import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** The first native relay frame. No buffering: the application stream starts at the next byte. */
final class PtyBridgeHello {
    static final int TYPE = 17;
    static final int PEER_TIMEOUT_MS = 1000;
    private static final SecureRandom RANDOM = new SecureRandom();

    interface Reader { void readFully(byte[] bytes) throws IOException; }

    static String newToken() {
        byte[] nonce = new byte[32];
        RANDOM.nextBytes(nonce);
        return HexFormat.of().formatHex(nonce);
    }

    static Reader socket(Socket socket, int timeoutMillis, LongSupplier clock) throws IOException {
        long deadline = clock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        var input = socket.getInputStream();
        return bytes -> {
            for (int offset = 0; offset < bytes.length;) {
                long left = deadline - clock.getAsLong();
                if (left <= 0) throw new SocketTimeoutException("Relay handshake timed out");
                // EVENT_WAIT: complete header and payload before the same deadline, including fragmented reads.
                socket.setSoTimeout((int)Math.max(1L, TimeUnit.NANOSECONDS.toMillis(left)));
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) throw new EOFException("Incomplete relay handshake");
                if (count == 0) throw new IOException("Empty relay handshake read");
                offset += count;
            }
        };
    }

    static byte[] payload(Reader input, int min, int max) throws IOException {
        byte[] header = new byte[5];
        input.readFully(header);
        int length = ByteBuffer.wrap(header).getInt(1);
        if (header[0] != TYPE || length < min || length > max) throw new IOException("Invalid relay handshake frame");
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        return bytes;
    }

    static boolean command(Reader input, String token) throws IOException {
        byte[] expected = token.getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(payload(input, expected.length, expected.length), expected);
    }

    private PtyBridgeHello() { }
}
