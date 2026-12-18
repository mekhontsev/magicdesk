package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class AndroidWindowProtocolTest {
    private static ByteBuffer hello(String name, int catalog, int fullscreen) {
        var buffer = ByteBuffer.allocate(552).order(ByteOrder.LITTLE_ENDIAN);
        buffer.position(64);
        buffer.put((byte)42);
        buffer.position(320);
        buffer.put(name.getBytes(StandardCharsets.UTF_8));
        buffer.position(544);
        return buffer.putInt(catalog).putInt(fullscreen);
    }

    @Test public void onlyNamesAndExplicitOperationsAreAdmitted() throws Exception {
        byte[] key = new byte[64];
        var packet = AndroidWindowProtocol.parse(hello("org.demo", 0, 1), key);
        assertEquals("org.demo", packet.packageName());
        var activation = packet.activate();
        assertEquals(272, activation.remaining());
        assertEquals(3, activation.getInt());
        assertEquals(1, activation.getInt());
        assertEquals(42, activation.get(16));
        assertTrue(AndroidWindowProtocol.parse(hello("", 1, 0), key).catalog());
        assertTrue(AndroidWindowProtocol.parse(hello("", 0, 0), key).packageName().isEmpty());
        for (var invalid : new ByteBuffer[]{hello("app", 1, 0), hello("", 1, 1), hello("", 2, 0),
                hello("", 0, -1), hello("org.demo/.Activity", 0, 0), hello("a..b", 0, 0),
                hello("a".repeat(224), 0, 0), hello("", 0, 0).put(0, (byte)1)})
            assertThrows(IOException.class, () -> AndroidWindowProtocol.parse(invalid, key));
    }

    @Test public void titleAndIdentityHaveIndependentBounds() {
        var reply = AndroidWindowProtocol.response("a".repeat(254) + "é", "org.demo");
        assertEquals(480, reply.remaining());
        assertEquals(0, reply.get(254));
        assertEquals("org.demo", new String(reply.array(), 256, 8, StandardCharsets.US_ASCII));
        assertEquals('o', AndroidWindowProtocol.response("\0\n", "org.demo").get(0));
    }
}
