package io.github.mekhontsev.magicdesk.hosted;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public final class HostedNotificationTest {
    /** The helper's md_notification_encode layout. */
    static byte[] payload(int id, int urgency, int flags, int timeout, String app, String summary, String body,
            String... actions) {
        var out = new ByteArrayOutputStream();
        int32(out, id);
        out.write(urgency);
        out.write(flags);
        int32(out, timeout);
        for (String text : List.of(app, summary, body)) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            out.write(bytes.length >> 8);
            out.write(bytes.length & 0xff);
            out.writeBytes(bytes);
        }
        out.write(actions.length / 2);
        for (String text : actions) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            out.write(bytes.length);
            out.writeBytes(bytes);
        }
        return out.toByteArray();
    }

    private static void int32(ByteArrayOutputStream out, int value) {
        for (int shift = 24; shift >= 0; shift -= 8) out.write(value >>> shift);
    }

    @Test public void decodesTheHelperPayload() throws IOException {
        var notification = HostedNotification.decode(payload(-2, HostedNotification.CRITICAL,
                HostedNotification.RESIDENT | HostedNotification.DEFAULT_ACTION, 5000, "Mail", "Inbox é", "Two new",
                "reply", "Reply", "archive", "Archive"));
        assertEquals(-2, notification.id());
        assertEquals(HostedNotification.CRITICAL, notification.urgency());
        assertTrue(notification.has(HostedNotification.RESIDENT));
        assertTrue(notification.has(HostedNotification.DEFAULT_ACTION));
        assertFalse(notification.has(HostedNotification.SILENT));
        assertEquals(5000, notification.timeout());
        assertEquals("Inbox é", notification.summary());
        assertEquals(List.of("reply", "archive"), notification.keys());
        assertEquals(List.of("Reply", "Archive"), notification.labels());
        assertArrayEquals(new String[] {"reply", "Reply", "archive", "Archive"}, notification.actions());
        // Binder carries the same notification as alternating keys and labels.
        assertEquals(notification, HostedNotification.of(-2, HostedNotification.CRITICAL,
                notification.flags(), 5000, "Mail", "Inbox é", "Two new", notification.actions()));
        assertEquals(List.of(), HostedNotification.decode(payload(1, 0, 0, -1, "", "", "")).keys());
    }

    @Test public void limitsMatchTheHelper() throws IOException {
        String app = "a".repeat(HostedNotification.APP_BYTES), summary = "é".repeat(HostedNotification.SUMMARY_BYTES / 2);
        String body = "b".repeat(HostedNotification.BODY_BYTES), key = "k".repeat(HostedNotification.ACTION_BYTES);
        var largest = HostedNotification.decode(payload(1, 1, 0, 0, app, summary, body,
                key, "1", "b", "2", "c", "3"));
        assertEquals(3, largest.keys().size());
        assertEquals(body, largest.body());
        for (byte[] invalid : List.of(
                payload(1, 1, 0, 0, app + "a", "", ""),
                payload(1, 1, 0, 0, "", summary + "s", ""),
                payload(1, 1, 0, 0, "", "", body + "b"),
                payload(1, 1, 0, 0, "", "", "", key + "k", "label"),
                payload(1, 1, 0, 0, "", "", "", "a", "1", "b", "2", "c", "3", "d", "4"))) {
            assertThrows(IOException.class, () -> HostedNotification.decode(invalid));
        }
    }

    @Test public void malformedPayloadsAreRejected() {
        byte[] valid = payload(1, 1, 0, -1, "App", "Summary", "Body", "open", "Open");
        for (int length = 0; length < valid.length; length++) {
            byte[] truncated = Arrays.copyOf(valid, length);
            assertThrows(IOException.class, () -> HostedNotification.decode(truncated));
        }
        byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
        byte[] invalidText = payload(1, 1, 0, 0, "", "", "x");
        invalidText[invalidText.length - 2] = (byte) 0xc3;
        for (byte[] invalid : List.of(trailing, invalidText,
                payload(0, 1, 0, 0, "", "", ""),
                payload(1, 3, 0, 0, "", "", ""),
                payload(1, 1, 8, 0, "", "", ""),
                payload(1, 1, 0, 0, "", "nul\0", ""),
                payload(1, 1, 0, 0, "", "", "", "", "Empty key"),
                payload(1, 1, 0, 0, "", "", "", "open", ""),
                payload(1, 1, 0, 0, "", "", "", "default", "Default is a flag"))) {
            assertThrows(IOException.class, () -> HostedNotification.decode(invalid));
        }
    }

    @Test public void invokedActionKeysAreValidatedAtEachBoundary() {
        assertEquals("default", HostedNotification.requireActionKey("default"));
        assertEquals("é".repeat(64), HostedNotification.requireActionKey("é".repeat(64)));
        for (String invalid : Arrays.asList(null, "", "a\0", "k".repeat(HostedNotification.ACTION_BYTES + 1))) {
            assertThrows(IllegalArgumentException.class, () -> HostedNotification.requireActionKey(invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> HostedNotification.of(1, 1, 0, 0, "", "", "",
                new String[] {"open"}));
        assertThrows(IllegalArgumentException.class, () -> HostedNotification.of(1, 1, 0, 0, "", "", "", null));
        assertThrows(IllegalArgumentException.class, () -> HostedNotification.of(1, 1, 0, 0, null, "", "",
                new String[0]));
    }
}
