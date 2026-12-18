package io.github.mekhontsev.magicdesk.hosted;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** UTF-8 fields with an unsigned one- or two-byte length in the Linux desktop service protocol. */
final class HostedWireText {
    private HostedWireText() { }

    static String read(ByteBuffer input, int width) throws IOException {
        int length = width == 2 ? input.getShort() & 0xffff : input.get() & 0xff;
        if (length > input.remaining()) throw new BufferUnderflowException();
        ByteBuffer bytes = input.slice();
        bytes.limit(length);
        input.position(input.position() + length);
        return StandardCharsets.UTF_8.newDecoder().decode(bytes).toString();
    }

    static void write(ByteArrayOutputStream output, String value, int width) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (width == 2) output.write(bytes.length >> 8);
        output.write(bytes.length);
        output.write(bytes, 0, bytes.length);
    }

    static void require(String value, int limit, boolean allowEmpty) {
        if (value == null || (!allowEmpty && value.isEmpty()) || value.indexOf('\0') >= 0
                || value.getBytes(StandardCharsets.UTF_8).length > limit)
            throw new IllegalArgumentException("Invalid desktop service text");
    }
}
