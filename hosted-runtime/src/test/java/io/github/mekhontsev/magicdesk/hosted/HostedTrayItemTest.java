package io.github.mekhontsev.magicdesk.hosted;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

public final class HostedTrayItemTest {
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13};

    /** The helper's tray item layout (native/linux-settings/tray.c publish). */
    static byte[] payload(int id, int status, int flags, String itemId, String title, String tooltip, int format,
            byte[] icon) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {(byte) (id >>> 24), (byte) (id >>> 16), (byte) (id >>> 8), (byte) id});
        out.write(status);
        out.write(flags);
        text(out, itemId, 1);
        text(out, title, 2);
        text(out, tooltip, 2);
        out.write(format);
        out.write(icon.length >> 8);
        out.write(icon.length & 0xff);
        out.writeBytes(icon);
        return out.toByteArray();
    }

    static byte[] argb(int id, String title, int width, int height, byte[] pixels) {
        var icon = new ByteArrayOutputStream();
        icon.writeBytes(new byte[] {(byte) (width >> 8), (byte) width, (byte) (height >> 8), (byte) height});
        icon.writeBytes(pixels);
        return payload(id, HostedTrayItem.ACTIVE, 0, "app", title, "", HostedTrayItem.ICON_ARGB, icon.toByteArray());
    }

    private static void text(ByteArrayOutputStream out, String value, int width) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (width == 2) out.write(bytes.length >> 8);
        out.write(bytes.length & 0xff);
        out.writeBytes(bytes);
    }

    @Test public void helperItemsDecodeAndRoundTrip() throws IOException {
        byte[] wire = payload(5, HostedTrayItem.ATTENTION, HostedTrayItem.HAS_MENU | HostedTrayItem.ITEM_IS_MENU,
                "chrome_status_icon_1", "Télégramme", "2 unread\nmessages", HostedTrayItem.ICON_PNG, PNG);
        HostedTrayItem item = HostedTrayItem.decode(wire);
        assertEquals(5, item.id());
        assertEquals(HostedTrayItem.ATTENTION, item.status());
        assertTrue(item.has(HostedTrayItem.HAS_MENU) && item.has(HostedTrayItem.ITEM_IS_MENU));
        assertEquals("Télégramme", item.label());
        assertEquals("2 unread\nmessages", item.tooltip());
        assertArrayEquals(PNG, item.icon());
        assertArrayEquals(wire, item.encode());
        assertEquals(item, HostedTrayItem.decode(item.encode()));
        // Untitled items are listed by the application's name for them.
        assertEquals("nm-applet", HostedTrayItem.decode(payload(6, HostedTrayItem.PASSIVE, 0, "nm-applet", "", "",
                HostedTrayItem.ICON_NONE, new byte[0])).label());
    }

    @Test public void pixmapsBecomeAndroidColors() throws IOException {
        byte[] pixels = {(byte) 0xff, 0x10, 0x20, 0x30, 0x00, (byte) 0xff, (byte) 0xff, (byte) 0xff};
        HostedTrayItem item = HostedTrayItem.decode(argb(7, "Pixmap", 2, 1, pixels));
        assertEquals(2, item.iconWidth());
        assertEquals(1, item.iconHeight());
        assertArrayEquals(new int[] {0xff102030, 0x00ffffff}, item.colors());
        assertArrayEquals(argb(7, "Pixmap", 2, 1, pixels), item.encode());
        // The decoded icon is a copy the caller cannot change.
        item.icon()[0] = 0;
        assertEquals(0xff102030, item.colors()[0]);
    }

    @Test public void invalidItemsAreRefused() {
        int edge = HostedTrayItem.PIXMAP_EDGE + 1;
        byte[] invalidUtf8 = payload(1, 1, 0, "id", "x", "", HostedTrayItem.ICON_NONE, new byte[0]);
        invalidUtf8[8] = (byte) 0xc3;
        for (byte[] invalid : new byte[][] {
                payload(0, 1, 0, "id", "Zero", "", HostedTrayItem.ICON_NONE, new byte[0]),
                payload(1, 3, 0, "id", "Status", "", HostedTrayItem.ICON_NONE, new byte[0]),
                payload(1, 1, 4, "id", "Flags", "", HostedTrayItem.ICON_NONE, new byte[0]),
                payload(1, 1, 0, "id", "Format", "", 3, new byte[0]),
                payload(1, 1, 0, "id", "None", "", HostedTrayItem.ICON_NONE, new byte[] {1}),
                payload(1, 1, 0, "id", "Svg", "", HostedTrayItem.ICON_PNG, "<svg/>".getBytes(StandardCharsets.UTF_8)),
                argb(1, "Large", edge, 1, new byte[edge * 4]),
                argb(1, "Short", 2, 2, new byte[15]),
                payload(1, 1, 0, "x".repeat(HostedTrayItem.ID_BYTES + 1), "", "", HostedTrayItem.ICON_NONE, new byte[0]),
                payload(1, 1, 0, "id", "x".repeat(HostedTrayItem.TEXT_BYTES + 1), "", HostedTrayItem.ICON_NONE,
                        new byte[0]),
                invalidUtf8}) {
            assertThrows(IOException.class, () -> HostedTrayItem.decode(invalid));
        }
        byte[] trailing = payload(1, 1, 0, "id", "Trailing", "", HostedTrayItem.ICON_NONE, new byte[0]);
        assertThrows(IOException.class, () -> HostedTrayItem.decode(java.util.Arrays.copyOf(trailing, trailing.length + 1)));
        assertThrows(IOException.class, () -> HostedTrayItem.decode(java.util.Arrays.copyOf(trailing, trailing.length - 1)));
        assertThrows(IOException.class, () -> HostedTrayItem.decode(new byte[HostedTrayItem.FRAME_BYTES + 1]));
    }

    @Test public void actionsAreTheHelpers() {
        for (int action = HostedTrayItem.ACTIVATE; action <= HostedTrayItem.SCROLL_DOWN; action++)
            assertTrue(HostedTrayItem.validAction(action));
        assertFalse(HostedTrayItem.validAction(0));
        assertFalse(HostedTrayItem.validAction(HostedTrayItem.SCROLL_DOWN + 1));
    }
}
