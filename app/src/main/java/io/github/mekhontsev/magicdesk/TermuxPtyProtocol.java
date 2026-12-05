package io.github.mekhontsev.magicdesk;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.function.LongSupplier;

/** Framing sent from the Termux-hosted PTY bridge to MagicDesk. */
final class TermuxPtyProtocol {
    static final int FRAME_HELLO = PtyBridgeHello.TYPE;
    static final int FRAME_OUTPUT = 18;
    static final int FRAME_CWD = 19;
    static final int FRAME_FOREGROUND_PROCESS = 20;
    static final int MAX_FRAME_BYTES = 1024 * 1024;
    private static final int PROCESS_HEADER_BYTES = 8;
    private static final int MAX_PROCESS_NAME_BYTES = 512;
    private static final int MAX_HELLO_BYTES = 192;

    private TermuxPtyProtocol() {
    }

    static String readIdentity(
            final Socket socket, final String expectedToken, final int timeoutMillis,
            final LongSupplier nanoTime) throws IOException {
        byte[] payload = PtyBridgeHello.payload(PtyBridgeHello.socket(socket, timeoutMillis, nanoTime), 1, MAX_HELLO_BYTES);
        return authenticatedIdentity(payload, expectedToken);
    }

    static Frame readFrame(final DataInputStream input) throws IOException {
        final int type;
        try {
            type = input.readUnsignedByte();
        } catch (EOFException error) {
            return null;
        }
        final int length = input.readInt();
        if (length < 0 || length > MAX_FRAME_BYTES) {
            throw new IOException("invalid Termux PTY frame length");
        }
        final byte[] payload = new byte[length];
        input.readFully(payload);
        return new Frame(type, payload);
    }

    static String authenticatedIdentity(final byte[] payload, final String expectedToken)
            throws IOException {
        final String value = new String(
                payload, StandardCharsets.US_ASCII);
        final int separator = value.indexOf(' ');
        if (separator < 1
                || !constantTimeEquals(
                        value.substring(0, separator), expectedToken)) {
            throw new IOException("invalid Termux PTY handshake");
        }
        return value.substring(separator + 1);
    }

    static TerminalProcessInfo parseForegroundProcess(final Frame frame)
            throws IOException {
        if (frame == null || frame.type != FRAME_FOREGROUND_PROCESS
                || frame.payload.length < PROCESS_HEADER_BYTES
                || frame.payload.length
                        > PROCESS_HEADER_BYTES + MAX_PROCESS_NAME_BYTES) {
            throw new IOException("invalid Termux foreground process frame");
        }
        final long processId = decodeUnsignedInt(frame.payload, 0);
        final long processGroupId = decodeUnsignedInt(frame.payload, 4);
        final String executable = new String(
                frame.payload,
                PROCESS_HEADER_BYTES,
                frame.payload.length - PROCESS_HEADER_BYTES,
                StandardCharsets.UTF_8);
        if (processId == 0L && processGroupId == 0L
                && executable.isEmpty()) {
            return TerminalProcessInfo.unknown();
        }
        if (processId < 1L || processGroupId < 1L
                || executable.indexOf('\0') >= 0
                || executable.indexOf('\n') >= 0
                || executable.indexOf('\r') >= 0) {
            throw new IOException("invalid Termux foreground process metadata");
        }
        final TerminalProcessInfo result = new TerminalProcessInfo(
                processId, processGroupId, executable);
        if (!result.isKnown()) {
            throw new IOException("missing Termux foreground process name");
        }
        return result;
    }

    private static long decodeUnsignedInt(
            final byte[] bytes, final int offset) {
        return ((long) bytes[offset] & 0xFFL) << 24
                | ((long) bytes[offset + 1] & 0xFFL) << 16
                | ((long) bytes[offset + 2] & 0xFFL) << 8
                | ((long) bytes[offset + 3] & 0xFFL);
    }

    private static boolean constantTimeEquals(
            final String first, final String second) {
        if (first == null || second == null) {
            return false;
        }
        int difference = first.length() ^ second.length();
        final int count = Math.max(first.length(), second.length());
        for (int index = 0; index < count; index++) {
            final char left = index < first.length() ? first.charAt(index) : 0;
            final char right = index < second.length() ? second.charAt(index) : 0;
            difference |= left ^ right;
        }
        return difference == 0;
    }

    static final class Frame {
        final int type;
        final byte[] payload;

        Frame(final int type, final byte[] payload) {
            this.type = type;
            this.payload = payload;
        }
    }

}
