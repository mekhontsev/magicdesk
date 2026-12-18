package io.github.mekhontsev.magicdesk;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class BinaryStreamsTest {
    @Test public void fragmentedReadsRespectTheBoundaryAndShortLastBlock() throws IOException {
        byte[] data = new byte[32001];
        for (int i = 0; i < data.length; i++) data[i] = (byte)i;
        var source = new ByteArrayInputStream(data) {
            @Override public int read(byte[] b, int off, int len) { return super.read(b, off, Math.min(7, len)); }
        };
        assertEquals(0, ByteStreams.readUpTo(source, 0).length);
        assertArrayEquals(Arrays.copyOfRange(data, 0, 8192), ByteStreams.readUpTo(source, 8192));
        assertEquals(8192 & 255, source.read());
        assertArrayEquals(Arrays.copyOfRange(data, 8193, 24578), ByteStreams.readUpTo(source, 16385));
        assertArrayEquals(Arrays.copyOfRange(data, 24578, data.length), ByteStreams.readAll(source));
        assertEquals(0, ByteStreams.readUpTo(source, 1024).length);
    }

    @Test public void hexMatchesJdkWireFormatAndRejectsNonAscii() {
        byte[] data = new byte[256];
        for (int i = 0; i < data.length; i++) data[i] = (byte) i;
        String encoded = java.util.HexFormat.of().formatHex(data);
        assertEquals(encoded, Hex.encode(data));
        assertArrayEquals(data, Hex.decode(encoded.toUpperCase(java.util.Locale.ROOT)));
        assertArrayEquals(data, Hex.decode(":" + encoded + ";", 1, encoded.length() + 1));
        for (String invalid : new String[] {"0", "-1", "fg", "01 ", "\uff10f"})
            assertThrows(IllegalArgumentException.class, () -> Hex.decode(invalid));
    }
}
