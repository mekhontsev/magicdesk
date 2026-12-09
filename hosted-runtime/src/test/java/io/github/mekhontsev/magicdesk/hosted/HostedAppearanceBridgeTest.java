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
        @Override public void postNotification(int peer, HostedNotification notification) {
            events.add("notify " + peer + " " + notification.id() + " " + notification.summary());
        }
        @Override public void withdrawNotification(int peer, int id) { events.add("withdraw " + peer + " " + id); }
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
    }
}
