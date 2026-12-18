package io.github.mekhontsev.magicdesk.hosted;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * A desktop notification from a Linux application session (org.freedesktop.Notifications),
 * validated again at each process boundary. {@code keys} and {@code labels} are its buttons;
 * the notification's own "default" action is the {@link #DEFAULT_ACTION} flag.
 */
public record HostedNotification(int id, int urgency, int flags, int timeout, String app, String summary,
        String body, List<String> keys, List<String> labels) {
    public static final int LOW = 0, NORMAL = 1, CRITICAL = 2;
    public static final int RESIDENT = 1, DEFAULT_ACTION = 2, SILENT = 4;
    /** Closure reasons of the notification specification. */
    public static final int EXPIRED = 1, DISMISSED = 2, CLOSED = 3;
    public static final String DEFAULT_KEY = "default";
    /** The helper's limits, in UTF-8 bytes. */
    public static final int APP_BYTES = 128, SUMMARY_BYTES = 1024, BODY_BYTES = 4096, ACTION_BYTES = 128;
    public static final int BUTTONS = 3;

    public HostedNotification {
        if (id == 0 || urgency < LOW || urgency > CRITICAL || (flags & ~(RESIDENT | DEFAULT_ACTION | SILENT)) != 0
                || keys == null || labels == null || keys.size() != labels.size() || keys.size() > BUTTONS)
            throw new IllegalArgumentException("Invalid Linux notification");
        HostedWireText.require(app, APP_BYTES, true);
        HostedWireText.require(summary, SUMMARY_BYTES, true);
        HostedWireText.require(body, BODY_BYTES, true);
        for (int index = 0; index < keys.size(); index++) {
            HostedWireText.require(keys.get(index), ACTION_BYTES, false);
            HostedWireText.require(labels.get(index), ACTION_BYTES, false);
            if (DEFAULT_KEY.equals(keys.get(index))) throw new IllegalArgumentException("Default action is not a button");
        }
        keys = List.copyOf(keys);
        labels = List.copyOf(labels);
    }

    public boolean has(int flag) { return (flags & flag) != 0; }

    /** Buttons as alternating keys and labels, as Binder carries them. */
    public String[] actions() {
        String[] actions = new String[keys.size() * 2];
        for (int index = 0; index < keys.size(); index++) {
            actions[index * 2] = keys.get(index);
            actions[index * 2 + 1] = labels.get(index);
        }
        return actions;
    }

    public static HostedNotification of(int id, int urgency, int flags, int timeout, String app, String summary,
            String body, String[] actions) {
        if (actions == null || actions.length % 2 != 0) throw new IllegalArgumentException("Invalid Linux notification actions");
        List<String> keys = new ArrayList<>(), labels = new ArrayList<>();
        for (int index = 0; index < actions.length; index += 2) {
            keys.add(actions[index]);
            labels.add(actions[index + 1]);
        }
        return new HostedNotification(id, urgency, flags, timeout, app, summary, body, keys, labels);
    }

    /** An invoked action key from Android: a button key or {@link #DEFAULT_KEY}. */
    public static String requireActionKey(String key) {
        HostedWireText.require(key, ACTION_BYTES, false);
        return key;
    }

    /** The helper's notification frame payload (see native/linux-settings/notifications.h). */
    static HostedNotification decode(byte[] payload) throws IOException {
        try {
            ByteBuffer input = ByteBuffer.wrap(payload);
            int id = input.getInt(), urgency = input.get() & 0xff, flags = input.get() & 0xff, timeout = input.getInt();
            String app = HostedWireText.read(input, 2), summary = HostedWireText.read(input, 2), body = HostedWireText.read(input, 2);
            int count = input.get() & 0xff;
            if (count > BUTTONS) throw new IOException("Too many Linux notification actions");
            List<String> keys = new ArrayList<>(count), labels = new ArrayList<>(count);
            for (int index = 0; index < count; index++) {
                keys.add(HostedWireText.read(input, 1));
                labels.add(HostedWireText.read(input, 1));
            }
            if (input.hasRemaining()) throw new IOException("Trailing Linux notification data");
            return new HostedNotification(id, urgency, flags, timeout, app, summary, body, keys, labels);
        } catch (BufferUnderflowException | IllegalArgumentException error) {
            throw new IOException("Malformed Linux notification", error);
        }
    }
}
