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
        @Override public void openUri(int peer, int request, String uri) {
            events.add("open " + peer + " " + request + " " + uri);
        }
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
        @Override public void peerClosed(int peer) { events.add("closed " + peer); }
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

    private static byte[] notification(int id, String summary) {
        return frame(HostedAppearanceBridge.NOTIFY, HostedNotificationTest.payload(id, 1, 0, -1, "", summary, ""));
    }

    private static byte[] withdrawal(int id) {
        return frame(HostedAppearanceBridge.WITHDRAW, new byte[] {(byte) (id >>> 24), (byte) (id >>> 16),
                (byte) (id >>> 8), (byte) id});
    }

    private static byte[] address(int request, byte[] uri) {
        return frame(HostedAppearanceBridge.OPEN_URI, join(new byte[] {(byte) (request >>> 24), (byte) (request >>> 16),
                (byte) (request >>> 8), (byte) request}, uri));
    }

    private static byte[] address(int request, String uri) {
        return address(request, uri.getBytes(StandardCharsets.UTF_8));
    }

    @Test public void addressFramesCarryTheirHelperAndRequest() throws IOException {
        String longest = "https://example.org/" + "a".repeat(HostedAppearanceBridge.MAX_URI_BYTES - 20);
        assertEquals(List.of("open 7 1 https://example.org/\u00e9", "open 7 -2 mailto:a@example.org",
                        "open 7 3 " + longest, "notify 7 4 Shown"),
                read(address(1, "https://example.org/\u00e9"), address(-2, "mailto:a@example.org"),
                        address(3, longest), notification(4, "Shown")));
    }

    @Test public void malformedAddressFramesEndTheConnection() {
        var recorder = new Recorder();
        byte[] stream = join(address(1, "https://example.org/"), address(0, "https://example.org/"),
                address(2, "https://example.org/"));
        assertThrows(IOException.class, () -> HostedAppearanceBridge.readRequests(
                new ByteArrayInputStream(stream), PEER, recorder));
        assertEquals(List.of("open 7 1 https://example.org/"), recorder.events);
        for (byte[] invalid : List.of(
                frame(HostedAppearanceBridge.OPEN_URI, new byte[0]),
                frame(HostedAppearanceBridge.OPEN_URI, new byte[] {0, 0, 0, 1}),
                address(1, new byte[] {'h', 0, 'x'}),
                address(1, new byte[] {(byte) 0xc3}),
                address(1, new byte[] {(byte) 0xed, (byte) 0xa0, (byte) 0x80}),
                address(1, "x".repeat(HostedAppearanceBridge.MAX_URI_BYTES + 1)))) {
            assertThrows(IOException.class, () -> read(invalid));
        }
    }

    @Test public void notificationFramesCarryTheirHelper() throws IOException {
        assertEquals(List.of("notify 7 1 First", "notify 7 1 Replaced",
                        "withdraw 7 1", "withdraw 7 -1", "closed 7"),
                read(notification(1, "First"), notification(1, "Replaced"),
                        withdrawal(1), withdrawal(-1), frame(4, new byte[0])));
    }

    @Test public void malformedFramesEndTheConnectionAfterEarlierRequests() {
        var recorder = new Recorder();
        byte[] stream = join(notification(2, "Shown"), frame(9, new byte[] {1}),
                withdrawal(3));
        assertThrows(IOException.class, () -> HostedAppearanceBridge.readRequests(
                new ByteArrayInputStream(stream), PEER, recorder));
        assertEquals(List.of("notify 7 2 Shown"), recorder.events);
        byte[] oversized = new byte[HostedAppearanceBridge.MAX_NOTIFICATION_BYTES + 1];
        for (byte[] invalid : List.of(frame(1, new byte[0]), new byte[] {1, 0},
                java.util.Arrays.copyOf(withdrawal(1), 5),
                frame(4, new byte[] {1}),
                new byte[] {1, (byte) 0x20, 1},
                frame(HostedAppearanceBridge.NOTIFY, oversized),
                frame(HostedAppearanceBridge.NOTIFY, new byte[] {0, 0, 0, 1}),
                frame(HostedAppearanceBridge.WITHDRAW, new byte[] {0, 0, 0, 1, 0}),
                frame(HostedAppearanceBridge.WITHDRAW, new byte[] {0, 0, 1}),
                withdrawal(0))) {
            assertThrows(IOException.class, () -> read(invalid));
        }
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
    @Test public void hostFramesMatchTheHelper() {
        assertArrayEquals(new byte[] {1, 0, 1, 2}, HostedAppearanceBridge.schemeFrame(HostedColorScheme.LIGHT));
        assertArrayEquals(join(new byte[] {2, 0, 11, 0, 0, 0, 5}, "default".getBytes(StandardCharsets.US_ASCII)),
                HostedAppearanceBridge.actionFrame(5, "default"));
        assertArrayEquals(new byte[] {3, 0, 5, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xfe, 2},
                HostedAppearanceBridge.closedFrame(-2, HostedNotification.DISMISSED));
        assertArrayEquals(new byte[] {4, 0, 5, 0, 0, 0, 9, 1}, HostedAppearanceBridge.uriResultFrame(9, true));
        assertArrayEquals(new byte[] {4, 0, 5, (byte) 0x80, 0, 0, 0, 0},
                HostedAppearanceBridge.uriResultFrame(Integer.MIN_VALUE, false));
        assertArrayEquals(new byte[] {5, 0, 5, 0, 0, 0, 9, HostedTrayItem.SCROLL_DOWN},
                HostedAppearanceBridge.trayActionFrame(9, HostedTrayItem.SCROLL_DOWN));
        assertArrayEquals(new byte[] {6, 0, 4, 0, 0, 0, 9}, HostedAppearanceBridge.trayMenuShownFrame(9));
        assertArrayEquals(new byte[] {7, 0, 8, 0, 0, 0, 9, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff},
                HostedAppearanceBridge.trayMenuEventFrame(9, -1));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.trayActionFrame(9, 0));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.trayActionFrame(9, 6));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.trayActionFrame(0, 1));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.trayMenuShownFrame(0));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.uriResultFrame(0, true));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.schemeFrame(3));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.actionFrame(5, ""));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.closedFrame(5, 0));
        assertThrows(IllegalArgumentException.class, () -> HostedAppearanceBridge.closedFrame(5, 5));
    }
}
