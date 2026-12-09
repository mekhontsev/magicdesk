package io.github.mekhontsev.magicdesk.hosted;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

public final class HostedTrayMenuTest {
    /**
     * The helper's menu layout (native/linux-settings/tray.c publish_menu): each entry is
     * {id, depth, flags} followed by its label.
     */
    static byte[] payload(int item, Object... entries) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {(byte) (item >>> 24), (byte) (item >>> 16), (byte) (item >>> 8), (byte) item});
        out.write(entries.length / 2 >> 8);
        out.write(entries.length / 2 & 0xff);
        for (int index = 0; index < entries.length; index += 2) {
            int[] entry = (int[]) entries[index];
            int id = entry[0];
            out.writeBytes(new byte[] {(byte) (id >>> 24), (byte) (id >>> 16), (byte) (id >>> 8), (byte) id});
            out.write(entry[1]);
            out.write(entry[2]);
            byte[] label = ((String) entries[index + 1]).getBytes(StandardCharsets.UTF_8);
            out.write(label.length);
            out.writeBytes(label);
        }
        return out.toByteArray();
    }

    @Test public void nestedMenusDecodeInDisplayOrder() throws IOException {
        int enabled = HostedTrayMenu.ENABLED;
        byte[] wire = payload(4,
                new int[] {1, 0, enabled | HostedTrayMenu.CHECK | HostedTrayMenu.CHECKED}, "Show window",
                new int[] {2, 0, HostedTrayMenu.SEPARATOR}, "",
                new int[] {3, 0, enabled | HostedTrayMenu.SUBMENU}, "Status",
                new int[] {4, 1, enabled | HostedTrayMenu.RADIO | HostedTrayMenu.CHECKED}, "Online",
                new int[] {5, 1, HostedTrayMenu.RADIO}, "Away",
                new int[] {6, 0, enabled}, "Quit");
        HostedTrayMenu menu = HostedTrayMenu.decode(wire);
        assertEquals(4, menu.item());
        assertEquals(6, menu.entries().size());
        assertTrue(menu.entries().get(0).has(HostedTrayMenu.CHECKED));
        assertTrue(menu.entries().get(1).has(HostedTrayMenu.SEPARATOR));
        assertEquals(1, menu.entries().get(4).depth());
        assertEquals("Quit", menu.entries().get(5).label());
        assertArrayEquals(wire, menu.encode());
        assertEquals(menu, HostedTrayMenu.decode(menu.encode()));
        assertEquals(0, HostedTrayMenu.decode(payload(4)).entries().size());
    }

    @Test public void malformedMenusAreRefused() {
        Object[] tooMany = new Object[(HostedTrayMenu.ENTRIES + 1) * 2];
        for (int index = 0; index < tooMany.length; index += 2) {
            tooMany[index] = new int[] {index, 0, HostedTrayMenu.ENABLED};
            tooMany[index + 1] = "Entry";
        }
        for (byte[] invalid : new byte[][] {
                payload(0),
                payload(4, new int[] {1, 1, HostedTrayMenu.ENABLED}, "Orphan"),
                payload(4, new int[] {1, 0, HostedTrayMenu.ENABLED}, "Leaf", new int[] {2, 1, 1}, "Not nested"),
                payload(4, new int[] {1, 0, HostedTrayMenu.SUBMENU}, "One", new int[] {2, 1, HostedTrayMenu.SUBMENU},
                        "Two", new int[] {3, 2, HostedTrayMenu.SUBMENU}, "Three", new int[] {4, 3, 1}, "Too deep"),
                payload(4, new int[] {1, 0, HostedTrayMenu.SEPARATOR | HostedTrayMenu.ENABLED}, ""),
                payload(4, new int[] {1, 0, 64}, "Flags"),
                payload(4, new int[] {1, 0, 1}, "x".repeat(HostedTrayMenu.LABEL_BYTES + 1)),
                payload(4, tooMany)}) {
            assertThrows(IOException.class, () -> HostedTrayMenu.decode(invalid));
        }
        byte[] trailing = payload(4, new int[] {1, 0, 1}, "Quit");
        assertThrows(IOException.class, () -> HostedTrayMenu.decode(java.util.Arrays.copyOf(trailing, trailing.length + 1)));
    }
}
