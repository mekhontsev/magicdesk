package io.github.mekhontsev.magicdesk.hosted;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public final class HostedAppearanceBridgeTest {
    private static final int PEER = 7;

    private static byte[] frame(int kind, byte[] payload) {
        var out = new ByteArrayOutputStream();
        out.write(kind);
        out.write(payload.length >> 8);
        out.write(payload.length & 0xff);
        out.writeBytes(payload);
        return out.toByteArray();
    }

    /** Requests in delivery order. */
    private static final class Recorder implements HostedAppearanceBridge.Requests {
        final List<String> events = new ArrayList<>();
        @Override public void openUri(String uri) { events.add("uri " + uri); }
        @Override public void postNotification(int peer, HostedNotification notification) {
            events.add("notify " + peer + " " + notification.id() + " " + notification.summary());
        }
        @Override public void withdrawNotification(int peer, int id) { events.add("withdraw " + peer + " " + id); }
        @Override public void trayItem(int peer, HostedTrayItem item) {
            events.add("tray " + peer + " " + item.id() + " " + item.label());
        }
        @Override public void trayRemoved(int peer, int id) { events.add("untray " + peer + " " + id); }
        @Override public void trayMenu(int peer, HostedTrayMenu menu) {
            events.add("menu " + peer + " " + menu.item() + " " + menu.entries().size());
        }
    }

    private static byte[] join(byte[]... frames) {
        var out = new ByteArrayOutputStream();
        for (byte[] frame : frames) out.writeBytes(frame);
        return out.toByteArray();
    }

    private static List<String> read(byte[]... frames) throws IOException {
        var recorder = new Recorder();
        HostedAppearanceBridge.readRequests(new ByteArrayInputStream(join(frames)), PEER, recorder);
        return recorder.events;
    }

    private static byte[] address(String text) {
        return frame(HostedAppearanceBridge.OPEN_URI, text.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] notification(int id, String summary) {
        return frame(HostedAppearanceBridge.NOTIFY, HostedNotificationTest.payload(id, 1, 0, -1, "", summary, ""));
    }

    private static byte[] withdrawal(int id) {
        return frame(HostedAppearanceBridge.WITHDRAW, new byte[] {(byte) (id >>> 24), (byte) (id >>> 16),
                (byte) (id >>> 8), (byte) id});
    }

    @Test public void addressFramesAreDeliveredUntilTheHelperCloses() throws IOException {
        assertEquals(List.of(), read());
        assertEquals(List.of("uri https://example.org/é", "uri mailto:a@example.org"),
                read(address("https://example.org/é"), address("mailto:a@example.org")));
        String largest = "h".repeat(HostedAppearanceBridge.MAX_URI_BYTES);
        assertEquals(List.of("uri " + largest), read(address(largest)));
    }

    @Test public void notificationFramesCarryTheirHelper() throws IOException {
        assertEquals(List.of("notify 7 1 First", "uri https://example.org", "notify 7 1 Replaced",
                        "withdraw 7 1", "withdraw 7 -1"),
                read(notification(1, "First"), address("https://example.org"), notification(1, "Replaced"),
                        withdrawal(1), withdrawal(-1)));
    }

    private static byte[] removal(int id) {
        return frame(HostedAppearanceBridge.TRAY_REMOVED, new byte[] {(byte) (id >>> 24), (byte) (id >>> 16),
                (byte) (id >>> 8), (byte) id});
    }

    @Test public void trayFramesCarryTheirHelper() throws IOException {
        byte[] item = HostedTrayItemTest.payload(3, HostedTrayItem.ACTIVE, 0, "nm-applet", "Network", "",
                HostedTrayItem.ICON_NONE, new byte[0]);
        byte[] menu = HostedTrayMenuTest.payload(3, new int[] {10, 0, HostedTrayMenu.ENABLED}, "Quit");
        assertEquals(List.of("tray 7 3 Network", "menu 7 3 1", "notify 7 1 Shown", "untray 7 3"),
                read(frame(HostedAppearanceBridge.TRAY_ITEM, item), frame(HostedAppearanceBridge.TRAY_MENU, menu),
                        notification(1, "Shown"), removal(3)));
        byte[] pixmap = new byte[HostedTrayItem.PIXMAP_EDGE * HostedTrayItem.PIXMAP_EDGE * 4];
        assertEquals(List.of("tray 7 4 Largest"), read(frame(HostedAppearanceBridge.TRAY_ITEM,
                HostedTrayItemTest.argb(4, "Largest", HostedTrayItem.PIXMAP_EDGE, HostedTrayItem.PIXMAP_EDGE, pixmap))));
        for (byte[] invalid : List.of(removal(0), frame(HostedAppearanceBridge.TRAY_REMOVED, new byte[] {0, 0, 1}),
                frame(HostedAppearanceBridge.TRAY_ITEM, java.util.Arrays.copyOf(item, item.length - 1)),
                frame(HostedAppearanceBridge.TRAY_MENU, HostedTrayMenuTest.payload(3,
                        new int[] {10, 1, HostedTrayMenu.ENABLED}, "Orphan")))) {
            assertThrows(IOException.class, () -> read(invalid));
        }
    }

    @Test public void malformedFramesEndTheConnectionAfterEarlierRequests() {
        var recorder = new Recorder();
        byte[] stream = join(address("https://example.org"), notification(2, "Shown"), frame(9, new byte[] {1}),
                address("https://example.com"));
        assertThrows(IOException.class, () -> HostedAppearanceBridge.readRequests(
                new ByteArrayInputStream(stream), PEER, recorder));
        assertEquals(List.of("uri https://example.org", "notify 7 2 Shown"), recorder.events);
        byte[] oversized = new byte[HostedAppearanceBridge.MAX_NOTIFICATION_BYTES + 1];
        for (byte[] invalid : List.of(frame(1, new byte[0]), new byte[] {1, 0},
                java.util.Arrays.copyOf(address("https://example.org"), 8),
                frame(1, new byte[] {(byte) 0xc3, (byte) 0x28}),
                new byte[] {1, (byte) 0x20, 1},
                frame(HostedAppearanceBridge.NOTIFY, oversized),
                frame(HostedAppearanceBridge.NOTIFY, new byte[] {0, 0, 0, 1}),
                frame(HostedAppearanceBridge.WITHDRAW, new byte[] {0, 0, 0, 1, 0}),
                frame(HostedAppearanceBridge.WITHDRAW, new byte[] {0, 0, 1}),
                withdrawal(0))) {
            assertThrows(IOException.class, () -> read(invalid));
        }
    }

    @Test public void hostFramesMatchTheHelper() {
        assertArrayEquals(new byte[] {1, 0, 1, 2}, HostedAppearanceBridge.schemeFrame(HostedColorScheme.LIGHT));
        assertArrayEquals(join(new byte[] {2, 0, 11, 0, 0, 0, 5}, "default".getBytes(StandardCharsets.US_ASCII)),
                HostedAppearanceBridge.actionFrame(5, "default"));
        assertArrayEquals(new byte[] {3, 0, 5, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xfe, 2},
                HostedAppearanceBridge.closedFrame(-2, HostedNotification.DISMISSED));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.schemeFrame(3));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.actionFrame(5, ""));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.closedFrame(5, 0));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.closedFrame(5, 5));
        assertArrayEquals(new byte[] {4, 0, 5, 0, 0, 0, 9, HostedTrayItem.SCROLL_DOWN},
                HostedAppearanceBridge.trayActionFrame(9, HostedTrayItem.SCROLL_DOWN));
        assertArrayEquals(new byte[] {5, 0, 4, 0, 0, 0, 9}, HostedAppearanceBridge.trayMenuShownFrame(9));
        assertArrayEquals(new byte[] {6, 0, 8, 0, 0, 0, 9, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff},
                HostedAppearanceBridge.trayMenuEventFrame(9, -1));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.trayActionFrame(9, 0));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.trayActionFrame(9, 6));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.trayActionFrame(0, 1));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.trayMenuShownFrame(0));
    }
}
